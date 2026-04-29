package lang.compiler

import lang.*
import lang.FormosaTypeMapping.{arrayTypeName, literalToC, literalType, mapType}
import lang.model.*
import lang.model.flow.Flow.{OrderedBinding, OrderedRegion, StructDef}
import lang.model.flow.OrderedFlow
import lang.source.SourceTemplateEngine
import lang.source.WebSourceGenerator
import prompt.CGenerationPrompt

import scala.collection.mutable

object FlowSourceGenerator:
  /** Placeholder expected type used while inferring loop bodies that may terminate with `recur` before `yield`. */
  private val LoopRecurTypePlaceholder = FormosaType.Named("<loop-recur>")

  final case class LoopContext(
      bindingVars: List[String],
      bindingTypes: List[FormosaType],
      resultVar: String,
      resultType: FormosaType
  )

  final case class Env(
      names: Map[String, String],
      types: Map[String, FormosaType],
      usedNames: Set[String],
      structMap: Map[String, StructDef],
      blockDefs: Map[String, BlockDef],
      builtinDefs: Map[String, BuiltinDef],
      generatedDefs: Map[String, GeneratedCallableDef],
      allFlows: Map[String, OrderedFlow],
      loop: Option[LoopContext],
      jsonTypes: mutable.LinkedHashSet[FormosaType]
  )

  def initialEnv(
      inputs: List[Port],
      structMap: Map[String, StructDef],
      blockDefs: Map[String, BlockDef],
      builtinDefs: Map[String, BuiltinDef],
      allFlows: Map[String, OrderedFlow],
      generatedDefs: Map[String, GeneratedCallableDef] = Map.empty
  ): Env =
    Env(
      names = inputs.map(port => port.name -> s"in_${port.name}").toMap,
      types = inputs.map(port => port.name -> port.tpe).toMap,
      usedNames = inputs.map(port => s"in_${port.name}").toSet,
      structMap = structMap,
      blockDefs = blockDefs,
      builtinDefs = builtinDefs,
      generatedDefs = generatedDefs,
      allFlows = allFlows,
      loop = None,
      jsonTypes = mutable.LinkedHashSet.empty[FormosaType]
    )

  def emitStatements(statements: List[OrderedStmt], env: Env): (List[String], Env) =
    statements.foldLeft((List.empty[String], env)) {
      case ((lines, currentEnv), OrderedStmt.Let(OrderedBinding(name, value))) =>
        val valueType = inferValueType(value, None, currentEnv)
        val (cName, namedEnv) = freshName(name, currentEnv)
        val emitEnv =
          namedEnv.copy(names = namedEnv.names + (name -> cName), types = namedEnv.types + (name -> valueType))
        val stmtLines =
          emitValueInto(value, cName, valueType, currentEnv.copy(names = namedEnv.names), declare = true)
        (lines ++ stmtLines, emitEnv)
      case ((lines, currentEnv), OrderedStmt.Discard(value)) =>
        (lines ++ emitDiscard(value, currentEnv), currentEnv)
    }

  /** Emits any locally inferred array typedefs that are not already present in the flow signature or shared structs.
    *
    * This keeps structured flow translation units self-contained when array temporaries are introduced only by local
    * inference inside the flow body.
    */
  def localArrayHeader(finalEnv: Env, structs: List[StructDef], signatureTypes: Iterable[FormosaType]): String =
    val declaredTypes = structs.flatMap(_.fields.map(_.tpe)) ++ signatureTypes
    val localArrayTypes =
      FormosaType
        .collectArrayTypes(finalEnv.types.values ++ finalEnv.jsonTypes)
        .diff(FormosaType.collectArrayTypes(declaredTypes))
    if localArrayTypes.isEmpty then ""
    else SourceTemplateEngine.renderTypesHeader(Nil, localArrayTypes) + "\n"

  /** Resolves the output type of a block, builtin, or sub-flow referenced from structured codegen. */
  private def callableOutputType(name: String, env: Env): FormosaType =
    if name == CompilerIntrinsics.ToJson then return FormosaType.String
    env.blockDefs
      .get(name)
      .map(_.output.tpe)
      .orElse(env.builtinDefs.get(name).map(_.output.tpe))
      .orElse(env.generatedDefs.get(name).map(_.output.tpe))
      .orElse(env.allFlows.get(name).map(_.output.tpe))
      .getOrElse(sys.error(s"Unknown callable '$name' during structured codegen"))

  /** Resolves the formal input ports of a callable referenced from structured codegen. */
  private def callableInputPorts(name: String, env: Env): List[Port] =
    if name == CompilerIntrinsics.ToJson then return Nil
    env.blockDefs
      .get(name)
      .map(_.inputs)
      .orElse(env.builtinDefs.get(name).map(_.inputs))
      .orElse(env.generatedDefs.get(name).map(_.inputs))
      .orElse(env.allFlows.get(name).map(_.inputs))
      .getOrElse(sys.error(s"Unknown callable '$name' during structured codegen"))

  private def lookupStructFieldType(structType: FormosaType, fieldName: String, env: Env): FormosaType =
    structType match
      case FormosaType.Named(name) =>
        env.structMap
          .get(name)
          .flatMap(_.fields.find(_.name == fieldName).map(_.tpe))
          .getOrElse(sys.error(s"Struct '$name' has no field '$fieldName'"))
      case other =>
        sys.error(s"Field access requires a struct type, got '${other.render}'")

  private def freshName(base: String, env: Env): (String, Env) =
    val sanitizedBase = CGenerationPrompt.sanitizeName(base)
    if !env.usedNames.contains(sanitizedBase) then (sanitizedBase, env.copy(usedNames = env.usedNames + sanitizedBase))
    else
      var idx = 1
      var candidate = s"${sanitizedBase}_$idx"
      while env.usedNames.contains(candidate) do
        idx += 1
        candidate = s"${sanitizedBase}_$idx"
      (candidate, env.copy(usedNames = env.usedNames + candidate))

  private def isSupportedMatchScalarType(tpe: FormosaType): Boolean = tpe match
    case FormosaType.Int32 | FormosaType.Int64 | FormosaType.Float64 | FormosaType.Bool | FormosaType.String => true
    case _                                                                                                   => false

  private def comparableMatchType(left: FormosaType, right: FormosaType): Option[FormosaType] =
    (left, right) match
      case (l, r) if l == r && isSupportedMatchScalarType(l) => Some(l)
      case (FormosaType.Int32, FormosaType.Int64) | (FormosaType.Int64, FormosaType.Int32) =>
        Some(FormosaType.Int64)
      case (FormosaType.Int32, FormosaType.Float64) | (FormosaType.Float64, FormosaType.Int32) =>
        Some(FormosaType.Float64)
      case (FormosaType.Int64, FormosaType.Float64) | (FormosaType.Float64, FormosaType.Int64) =>
        Some(FormosaType.Float64)
      case _ =>
        None

  private def inferMatchComparableType(left: OrderedAtom, right: OrderedAtom, env: Env): FormosaType =
    val leftType = inferAtomType(left, None, env)
    val rightType = inferAtomType(right, None, env)
    if !isSupportedMatchScalarType(leftType) then
      sys.error(s"Match supports only int, long, double, bool, and string scrutinees, got '${leftType.render}'")
    comparableMatchType(leftType, rightType).getOrElse {
      sys.error(s"Match case type mismatch: cannot compare '${leftType.render}' with '${rightType.render}'")
    }

  /** Infers the concrete struct type of an untyped struct literal from context or field shape. */
  private def inferStructLiteralType(
      fields: List[(String, OrderedAtom)],
      expectedType: Option[FormosaType],
      env: Env
  ): FormosaType =
    def isCompatibleWith(structDef: StructDef): Boolean =
      val structFields = structDef.fields.map(_.name).toSet
      val literalFields = fields.map(_._1).toSet
      structFields == literalFields &&
      fields.forall { case (name, atom) =>
        val fieldType = lookupStructFieldType(FormosaType.Named(structDef.name), name, env)
        inferAtomType(atom, Some(fieldType), env) == fieldType
      }

    expectedType match
      case Some(tpe @ FormosaType.Named(name)) if env.structMap.contains(name) =>
        val structDef = env.structMap(name)
        if !isCompatibleWith(structDef) then sys.error(s"Struct literal does not match expected type '${tpe.render}'")
        tpe
      case Some(tpe) if tpe != LoopRecurTypePlaceholder =>
        sys.error(s"Expected struct type for struct literal, got '${tpe.render}'")
      case _ =>
        val matches = env.structMap.values.filter(isCompatibleWith).map(_.name).toList
        matches match
          case only :: Nil => FormosaType.Named(only)
          case Nil =>
            sys.error(s"Could not infer struct literal type from fields {${fields.map(_._1).mkString(", ")}}")
          case many => sys.error(s"Struct literal is ambiguous between types: ${many.sorted.mkString(", ")}")

  /** Infers the concrete fixed-size array type for an array literal.
    *
    * When an expected array type is available it is enforced exactly, including the element type and item count.
    * Otherwise the literal's type is derived from the first item and all remaining items must unify with it.
    */
  private def inferArrayLiteralType(
      items: List[OrderedAtom],
      expectedType: Option[FormosaType],
      env: Env
  ): FormosaType =
    expectedType match
      case Some(arrayType @ FormosaType.Array(elementType, size)) if !expectedType.contains(LoopRecurTypePlaceholder) =>
        if items.length != size then
          sys.error(
            s"Array literal does not match expected type '${arrayType.render}': expected $size item(s), got ${items.length}"
          )
        items.foreach(item =>
          if inferAtomType(item, Some(elementType), env) != elementType then
            sys.error(s"Array literal element does not match expected type '${elementType.render}'")
        )
        arrayType
      case Some(tpe) if tpe != LoopRecurTypePlaceholder =>
        sys.error(s"Expected array type for array literal, got '${tpe.render}'")
      case _ =>
        if items.isEmpty then sys.error("Could not infer empty array literal type without an expected type")
        val elementType = inferAtomType(items.head, None, env)
        items.tail.foreach { item =>
          val itemType = inferAtomType(item, Some(elementType), env)
          if itemType != elementType then
            sys.error(
              s"Array literal elements must share one type, got '${elementType.render}' and '${itemType.render}'"
            )
        }
        FormosaType.Array(elementType, items.length)

  /** Infers the semantic type of an ordered atom, including struct fields, array literals, and indexing. */
  private def inferAtomType(atom: OrderedAtom, expectedType: Option[FormosaType], env: Env): FormosaType = atom match
    case OrderedAtom.Var(name) =>
      env.types.getOrElse(name, sys.error(s"Unknown variable '$name' during structured codegen"))
    case OrderedAtom.Literal(value) =>
      literalType(value)
    case OrderedAtom.Equal(left, right) =>
      inferMatchComparableType(left, right, env)
      FormosaType.Bool
    case OrderedAtom.Struct(fields) =>
      inferStructLiteralType(fields, expectedType, env)
    case OrderedAtom.Field(target, name) =>
      lookupStructFieldType(inferAtomType(target, None, env), name, env)
    case OrderedAtom.Array(items) =>
      inferArrayLiteralType(items, expectedType, env)
    case OrderedAtom.Index(target, index) =>
      if inferAtomType(index, Some(FormosaType.Int32), env) != FormosaType.Int32 then
        sys.error("Array index must be int")
      inferAtomType(target, None, env) match
        case FormosaType.Array(elementType, _) => elementType
        case other                             => sys.error(s"Indexing requires an array type, got '${other.render}'")

  private def inferRegionType(region: OrderedRegion, expectedType: Option[FormosaType], env: Env): FormosaType =
    val (_, regionEnv) = inferStatements(region.statements, env)
    inferValueType(region.result, expectedType, regionEnv)

  private def inferLoopControlType(
      value: OrderedValue,
      expectedType: Option[FormosaType],
      env: Env,
      loopBindingTypes: List[FormosaType]
  ): FormosaType =
    value match
      case OrderedValue.Yield(inner) =>
        inferValueType(inner, expectedType, env)
      case OrderedValue.Recur(args) =>
        if args.length != loopBindingTypes.length then
          sys.error(s"Loop recur expects ${loopBindingTypes.length} argument(s), got ${args.length}")
        args.zip(loopBindingTypes).foreach { case (arg, expected) =>
          val argType = inferAtomType(arg, Some(expected), env)
          if argType != expected then
            sys.error(s"Loop recur argument type mismatch: expected '${expected.render}', got '${argType.render}'")
        }
        expectedType.getOrElse(LoopRecurTypePlaceholder)
      case OrderedValue.Condition(cond, thenBranch, elseBranch, _) =>
        val condType = inferAtomType(cond, Some(FormosaType.Bool), env)
        if condType != FormosaType.Bool then sys.error(s"If condition must be bool, got '${condType.render}'")
        val thenType = inferLoopControlRegionType(thenBranch, expectedType, env, loopBindingTypes)
        val elseExpected = if thenType == LoopRecurTypePlaceholder then expectedType else Some(thenType)
        val elseType = inferLoopControlRegionType(elseBranch, elseExpected, env, loopBindingTypes)
        if thenType == LoopRecurTypePlaceholder then elseType
        else if elseType == LoopRecurTypePlaceholder then thenType
        else if thenType == elseType then thenType
        else sys.error(s"If branches in loop control must agree, got '${thenType.render}' and '${elseType.render}'")
      case other =>
        sys.error(s"Loop body must terminate with yield/recur, found '$other'")

  private def inferLoopControlRegionType(
      region: OrderedRegion,
      expectedType: Option[FormosaType],
      env: Env,
      loopBindingTypes: List[FormosaType]
  ): FormosaType =
    val (_, regionEnv) = inferStatements(region.statements, env)
    inferLoopControlType(region.result, expectedType, regionEnv, loopBindingTypes)

  private def inferValueType(value: OrderedValue, expectedType: Option[FormosaType], env: Env): FormosaType =
    value match
      case OrderedValue.Atom(atom) =>
        inferAtomType(atom, expectedType, env)
      case OrderedValue.Call(_, callee, args) =>
        if callee == CompilerIntrinsics.ToJson then
          if args.length != 1 then sys.error(s"Intrinsic 'toJson' expects 1 argument, got ${args.length}")
          val jsonType = inferAtomType(args.head, None, env)
          if jsonType == FormosaType.Unit then sys.error("JSON serialization does not support unit")
          FormosaType.String
        else
          val inputPorts = callableInputPorts(callee, env)
          args.zipAll(inputPorts, null, null).foreach {
            case (arg, port) if arg != null && port != null =>
              val argType = inferAtomType(arg, Some(port.tpe), env)
              if argType != port.tpe then
                sys.error(s"Call to '$callee' expected '${port.tpe.render}' for '${port.name}', got '${argType.render}'")
            case _ => ()
          }
          callableOutputType(callee, env)
      case OrderedValue.Yield(inner) =>
        env.loop match
          case Some(loopCtx) =>
            val resultType = inferValueType(inner, Some(loopCtx.resultType), env)
            if resultType != loopCtx.resultType then
              sys.error(
                s"Loop yield type mismatch: expected '${loopCtx.resultType.render}', got '${resultType.render}'"
              )
            loopCtx.resultType
          case None =>
            sys.error("'yield' is only valid inside loop code generation")
      case OrderedValue.Recur(args) =>
        env.loop match
          case Some(loopCtx) =>
            if args.length != loopCtx.bindingTypes.length then
              sys.error(s"Loop recur expects ${loopCtx.bindingTypes.length} argument(s), got ${args.length}")
            args.zip(loopCtx.bindingTypes).foreach { case (arg, expected) =>
              val argType = inferAtomType(arg, Some(expected), env)
              if argType != expected then
                sys.error(s"Loop recur argument type mismatch: expected '${expected.render}', got '${argType.render}'")
            }
            loopCtx.resultType
          case None =>
            sys.error("'recur' is only valid inside loop code generation")
      case OrderedValue.Condition(cond, thenBranch, elseBranch, requireUnitResult) =>
        val condType = inferAtomType(cond, Some(FormosaType.Bool), env)
        if condType != FormosaType.Bool then sys.error(s"If condition must be bool, got '${condType.render}'")
        val branchExpected = if requireUnitResult then Some(FormosaType.Unit) else expectedType
        val thenType = inferRegionType(thenBranch, branchExpected, env)
        val elseType =
          inferRegionType(elseBranch, if requireUnitResult then Some(FormosaType.Unit) else Some(thenType), env)
        if thenType != elseType then
          sys.error(s"If branches must agree, got '${thenType.render}' and '${elseType.render}'")
        if requireUnitResult && thenType != FormosaType.Unit then
          sys.error(s"Statement-form match branches must be unit, got '${thenType.render}'")
        thenType
      case OrderedValue.Loop(bindings, body) =>
        val (loopEnv, bindingTypes) = bindings.foldLeft((env, List.empty[FormosaType])) {
          case ((currentEnv, types), binding) =>
            val bindingType = inferAtomType(binding.initialValue, None, currentEnv)
            val nextEnv = currentEnv.copy(types = currentEnv.types + (binding.name -> bindingType))
            (nextEnv, types :+ bindingType)
        }
        val loopType = inferLoopControlRegionType(body, expectedType, loopEnv, bindingTypes)
        if loopType == LoopRecurTypePlaceholder then
          sys.error("Could not infer loop result type from recur-only loop body")
        loopType

  private def inferStatements(statements: List[OrderedStmt], env: Env): (List[FormosaType], Env) =
    statements.foldLeft((List.empty[FormosaType], env)) {
      case ((types, currentEnv), OrderedStmt.Let(OrderedBinding(name, value))) =>
        val valueType = inferValueType(value, None, currentEnv)
        (types :+ valueType, currentEnv.copy(types = currentEnv.types + (name -> valueType)))
      case ((types, currentEnv), OrderedStmt.Discard(_)) =>
        (types, currentEnv)
    }

  /** Emits a compound literal for a generated array-wrapper typedef. */
  private def renderArrayLiteral(items: List[OrderedAtom], arrayType: FormosaType.Array, env: Env): String =
    val renderedItems = items.map(item => renderAtom(item, Some(arrayType.elementType), env)).mkString(", ")
    s"((${arrayTypeName(arrayType)}){ .data = { $renderedItems } })"

  /** Renders an ordered atom as a C expression, using wrapper typedefs for array values. */
  private def renderAtom(atom: OrderedAtom, expectedType: Option[FormosaType], env: Env): String = atom match
    case OrderedAtom.Var(name) =>
      env.names.getOrElse(name, sys.error(s"Unknown variable '$name' during structured codegen"))
    case OrderedAtom.Literal(value) =>
      literalToC(value)
    case OrderedAtom.Equal(left, right) =>
      inferMatchComparableType(left, right, env) match
        case FormosaType.String =>
          s"(strcmp(${renderAtom(left, Some(FormosaType.String), env)}, ${renderAtom(right, Some(FormosaType.String), env)}) == 0)"
        case commonType =>
          s"(${renderAtom(left, Some(commonType), env)} == ${renderAtom(right, Some(commonType), env)})"
    case OrderedAtom.Struct(fields) =>
      val structType = inferStructLiteralType(fields, expectedType, env)
      val fieldValues = fields.toMap
      val structName = structType match
        case FormosaType.Named(name) => name
        case other                   => sys.error(s"Expected struct type, got '${other.render}'")
      val initializers = env
        .structMap(structName)
        .fields
        .map { field =>
          val rendered = renderAtom(
            fieldValues.getOrElse(field.name, sys.error(s"Missing field '${field.name}'")),
            Some(field.tpe),
            env
          )
          s".${field.name} = $rendered"
        }
        .mkString(", ")
      s"(($structName){ $initializers })"
    case OrderedAtom.Field(target, name) =>
      val targetType = inferAtomType(target, None, env)
      s"(${renderAtom(target, Some(targetType), env)}).$name"
    case OrderedAtom.Array(items) =>
      val arrayType = inferArrayLiteralType(items, expectedType, env).asInstanceOf[FormosaType.Array]
      renderArrayLiteral(items, arrayType, env)
    case OrderedAtom.Index(target, index) =>
      inferAtomType(target, None, env) match
        case arrayType: FormosaType.Array =>
          s"(${renderAtom(target, Some(arrayType), env)}).data[${renderAtom(index, Some(FormosaType.Int32), env)}]"
        case other =>
          sys.error(s"Indexing requires an array type, got '${other.render}'")

  private def indent(lines: List[String], level: Int = 1): List[String] =
    val prefix = "  " * level
    lines.map(line => if line.isBlank then line else prefix + line)

  private def emitRegionInto(
      region: OrderedRegion,
      targetVar: String,
      targetType: FormosaType,
      env: Env
  ): List[String] =
    val (stmtLines, regionEnv) = emitStatements(region.statements, env)
    val resultLines = emitValueInto(region.result, targetVar, targetType, regionEnv, declare = false)
    List("{") ++ indent(stmtLines ++ resultLines) ++ List("}")

  private def emitRegionDiscard(region: OrderedRegion, env: Env): List[String] =
    val (stmtLines, regionEnv) = emitStatements(region.statements, env)
    val resultLines = emitDiscard(region.result, regionEnv)
    List("{") ++ indent(stmtLines ++ resultLines) ++ List("}")

  private def emitLoopControl(value: OrderedValue, env: Env): List[String] =
    env.loop match
      case None => sys.error("Internal error: loop control emission outside loop")
      case Some(loopCtx) =>
        value match
          case OrderedValue.Yield(inner) =>
            val exitLines =
              if loopCtx.resultType == FormosaType.Unit then emitDiscard(inner, env.copy(loop = None))
              else emitValueInto(inner, loopCtx.resultVar, loopCtx.resultType, env.copy(loop = None), declare = false)
            exitLines ++ List("break;")
          case OrderedValue.Recur(args) =>
            val renderedArgs = args.zip(loopCtx.bindingTypes).zipWithIndex.map { case ((arg, argType), idx) =>
              val tempName = s"${loopCtx.bindingVars(idx)}__next"
              val decl = s"${mapType(argType)} $tempName = ${renderAtom(arg, Some(argType), env)};"
              (decl, s"${loopCtx.bindingVars(idx)} = $tempName;")
            }
            renderedArgs.map(_._1) ++ renderedArgs.map(_._2) ++ List("continue;")
          case OrderedValue.Condition(cond, thenBranch, elseBranch, _) =>
            val condExpr = renderAtom(cond, Some(FormosaType.Bool), env)
            List(s"if ($condExpr)") ++ emitControlBranch(thenBranch, env) ++ List("else") ++ emitControlBranch(
              elseBranch,
              env
            )
          case other =>
            sys.error(s"Loop body must terminate with yield/recur, found '$other'")

  private def emitControlBranch(region: OrderedRegion, env: Env): List[String] =
    val (stmtLines, regionEnv) = emitStatements(region.statements, env)
    val resultLines = emitLoopControl(region.result, regionEnv)
    List("{") ++ indent(stmtLines ++ resultLines) ++ List("}")

  private def renderToJsonCall(args: List[OrderedAtom], env: Env): String =
    if args.length != 1 then sys.error(s"Intrinsic 'toJson' expects 1 argument, got ${args.length}")
    val jsonType = inferAtomType(args.head, None, env)
    if jsonType == FormosaType.Unit then sys.error("JSON serialization does not support unit")
    env.jsonTypes += jsonType
    s"${WebSourceGenerator.jsonValueFunctionName(jsonType)}(${renderAtom(args.head, Some(jsonType), env)})"

  private def emitDiscard(value: OrderedValue, env: Env): List[String] = value match
    case OrderedValue.Atom(atom) =>
      val atomType = inferAtomType(atom, None, env)
      if atomType == FormosaType.Unit then Nil else List(s"(void)(${renderAtom(atom, Some(atomType), env)});")
    case OrderedValue.Call(_, callee, args) if callee == CompilerIntrinsics.ToJson =>
      List(s"(void)${renderToJsonCall(args, env)};")
    case OrderedValue.Call(_, callee, args) =>
      val retType = callableOutputType(callee, env)
      val cName = CGenerationPrompt.sanitizeName(callee)
      val argExprs = callableInputPorts(callee, env)
        .zip(args)
        .map { case (port, arg) =>
          renderAtom(arg, Some(port.tpe), env)
        }
        .mkString(", ")
      if retType == FormosaType.Unit then List(s"$cName($argExprs);")
      else List(s"(void)$cName($argExprs);")
    case OrderedValue.Condition(_, _, _, _) | OrderedValue.Loop(_, _) =>
      val tmpType = inferValueType(value, None, env)
      if tmpType == FormosaType.Unit then
        value match
          case OrderedValue.Condition(cond, thenBranch, elseBranch, _) =>
            val condExpr = renderAtom(cond, Some(FormosaType.Bool), env)
            List(s"if ($condExpr)") ++ emitRegionDiscard(thenBranch, env) ++ List("else") ++ emitRegionDiscard(
              elseBranch,
              env
            )
          case OrderedValue.Loop(bindings, body) =>
            val (bindingDecls, loopEnv) = bindings.foldLeft((List.empty[String], env)) {
              case ((lines, currentEnv), binding) =>
                val bindingType = inferAtomType(binding.initialValue, None, currentEnv)
                val (cName, namedEnv) = freshName(binding.name, currentEnv)
                val nextEnv = namedEnv.copy(
                  names = namedEnv.names + (binding.name -> cName),
                  types = namedEnv.types + (binding.name -> bindingType)
                )
                val declLine =
                  s"${mapType(bindingType)} $cName = ${renderAtom(binding.initialValue, Some(bindingType), currentEnv)};"
                (lines :+ declLine, nextEnv)
            }
            val loopBindingVars = bindings.map(binding => loopEnv.names(binding.name))
            val loopBindingTypes = bindings.map(binding => loopEnv.types(binding.name))
            val loopCtx =
              loopEnv.copy(loop = Some(LoopContext(loopBindingVars, loopBindingTypes, "", FormosaType.Unit)))
            val (bodyStmtLines, bodyEnv) = emitStatements(body.statements, loopCtx)
            val controlLines = emitLoopControl(body.result, bodyEnv)
            bindingDecls ++ List("while (1) {") ++ indent(bodyStmtLines ++ controlLines) ++ List("}")
          case _ =>
            Nil
      else
        val (tmpName, nextEnv) = freshName("__discard", env)
        emitValueInto(value, tmpName, tmpType, nextEnv, declare = true)
    case OrderedValue.Yield(_) | OrderedValue.Recur(_) =>
      emitLoopControl(value, env)

  private def emitValueInto(
      value: OrderedValue,
      targetVar: String,
      targetType: FormosaType,
      env: Env,
      declare: Boolean
  ): List[String] =
    val cType = mapType(targetType)
    def assign(expr: String): List[String] =
      if declare then List(s"$cType $targetVar = $expr;") else List(s"$targetVar = $expr;")

    value match
      case OrderedValue.Atom(atom) =>
        assign(renderAtom(atom, Some(targetType), env))
      case OrderedValue.Call(_, callee, args) =>
        if callee == CompilerIntrinsics.ToJson then assign(renderToJsonCall(args, env))
        else
          val cName = CGenerationPrompt.sanitizeName(callee)
          val argExprs = callableInputPorts(callee, env)
            .zip(args)
            .map { case (port, arg) =>
              renderAtom(arg, Some(port.tpe), env)
            }
            .mkString(", ")
          assign(s"$cName($argExprs)")
      case OrderedValue.Condition(cond, thenBranch, elseBranch, _) =>
        val condExpr = renderAtom(cond, Some(FormosaType.Bool), env)
        val decl = if declare then List(s"$cType $targetVar;") else Nil
        decl ++ List(s"if ($condExpr)") ++ emitRegionInto(thenBranch, targetVar, targetType, env) ++ List(
          "else"
        ) ++ emitRegionInto(elseBranch, targetVar, targetType, env)
      case OrderedValue.Loop(bindings, body) =>
        val decl = if declare then List(s"$cType $targetVar;") else Nil
        val (bindingDecls, loopEnv) = bindings.foldLeft((List.empty[String], env)) {
          case ((lines, currentEnv), binding) =>
            val bindingType = inferAtomType(binding.initialValue, None, currentEnv)
            val (cName, namedEnv) = freshName(binding.name, currentEnv)
            val nextEnv = namedEnv.copy(
              names = namedEnv.names + (binding.name -> cName),
              types = namedEnv.types + (binding.name -> bindingType)
            )
            val declLine =
              s"${mapType(bindingType)} $cName = ${renderAtom(binding.initialValue, Some(bindingType), currentEnv)};"
            (lines :+ declLine, nextEnv)
        }
        val loopBindingVars = bindings.map(binding => loopEnv.names(binding.name))
        val loopBindingTypes = bindings.map(binding => loopEnv.types(binding.name))
        val loopCtx = loopEnv.copy(loop = Some(LoopContext(loopBindingVars, loopBindingTypes, targetVar, targetType)))
        val (bodyStmtLines, bodyEnv) = emitStatements(body.statements, loopCtx)
        val controlLines = emitLoopControl(body.result, bodyEnv)
        decl ++ bindingDecls ++ List("while (1) {") ++ indent(bodyStmtLines ++ controlLines) ++ List("}")
      case OrderedValue.Yield(_) | OrderedValue.Recur(_) =>
        emitLoopControl(value, env)
