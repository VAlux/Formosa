package lang.compiler

import lang.*
import _root_.backend.go.FormosaGoTypeMapping.{copyLists, fieldName, literalToGo, literalType, mapType, quoteGoString, sanitizeName, sanitizeTypeName}
import lang.model.*
import lang.model.flow.Flow.{OrderedBinding, OrderedLoopBinding, OrderedRegion, StructDef}
import lang.model.flow.{FlowLiteral, FlowOperator, OrderedFlow}

import java.nio.file.Path

object FlowGoSourceGenerator:
  private val LoopRecurTypePlaceholder = FormosaType.Named("<loop-recur>")

  /** Go packages that generated code uses next to local variables, which must not hide them. */
  private val packageNames = Set("fmt", "os", "strconv", "strings")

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
      callableName: String => String = sanitizeName,
      /** Checks indexes and names this callable if the source line is unknown. Exported libraries have no failure
        * runtime, so they leave the check to Go and always copy a list to join it.
        */
      indexOwner: Option[String] = None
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
      names = inputs.map(port => port.name -> s"in_${sanitizeName(port.name)}").toMap,
      types = inputs.map(port => port.name -> port.tpe).toMap,
      usedNames = inputs.map(port => s"in_${sanitizeName(port.name)}").toSet ++ packageNames,
      structMap = structMap,
      blockDefs = blockDefs,
      builtinDefs = builtinDefs,
      generatedDefs = generatedDefs,
      allFlows = allFlows,
      loop = None
    )

  /** Go packages that `tree` needs beyond those of its file template. */
  def imports(tree: Any): Set[String] =
    var needed = Set.empty[String]
    TypeDependencies.visit(tree) { case _: OrderedAtom.Text => needed += "strconv" }
    needed

  def emitStatements(statements: List[OrderedStmt], env: Env): (List[String], Env) =
    statements.foldLeft((List.empty[String], env)) {
      case ((lines, currentEnv), OrderedStmt.Let(OrderedBinding(name, value))) =>
        val valueType = inferValueType(value, None, currentEnv)
        val (goName, namedEnv) = freshName(name, currentEnv)
        val emitEnv =
          namedEnv.copy(names = namedEnv.names + (name -> goName), types = namedEnv.types + (name -> valueType))
        val stmtLines = emitValueInto(value, goName, valueType, currentEnv.copy(names = namedEnv.names), declare = true)
        (lines ++ stmtLines, emitEnv)
      case ((lines, currentEnv), OrderedStmt.Discard(value)) =>
        (lines ++ emitDiscard(value, currentEnv), currentEnv)
      case ((lines, currentEnv), OrderedStmt.Branch(names, cond, yes, no)) =>
        val types = branchTypes(yes, no, currentEnv)
        val joined = declareNames(names, types, currentEnv)
        val targets = names.map(joined.names)
        val inner = currentEnv.copy(usedNames = joined.usedNames)
        val declarations = targets.zip(types).map((target, tpe) => s"var $target ${mapType(tpe)}")
        val condition = renderAtom(cond, Some(FormosaType.Bool), currentEnv)
        val thenLines = emitBlock(yes, targets, types, inner)
        val elseLines = emitBlock(no, targets, types, inner)
        val branch =
          if elseLines.isEmpty then List(s"if $condition {") ++ indent(thenLines) ++ List("}")
          else emitIfElse(condition, thenLines, elseLines)
        (lines ++ declarations ++ branch ++ targets.map(target => s"_ = $target"), joined)
      case ((lines, currentEnv), OrderedStmt.Repeat(bindings, test, cond, body)) =>
        val types = bindings.map(b => inferAtomType(b.initialValue, None, currentEnv))
        val loopEnv = declareNames(bindings.map(_.name), types, currentEnv)
        val targets = bindings.map(b => loopEnv.names(b.name))
        val declarations = bindings.zip(targets).zip(types).map { case ((binding, target), tpe) =>
          s"var $target ${mapType(tpe)} = ${renderAtom(binding.initialValue, Some(tpe), currentEnv)}"
        }
        val (testLines, testEnv) = emitStatements(test, loopEnv)
        val exit = List(s"if !(${renderAtom(cond, Some(FormosaType.Bool), testEnv)}) {", "  break", "}")
        val (bodyLines, bodyEnv) = emitStatements(body.statements, loopEnv)
        val next = body.values.zip(targets).zip(types).map { case ((value, target), tpe) =>
          checkUpdate(value, tpe, bodyEnv)
          (s"var ${target}__next ${mapType(tpe)} = ${renderAtom(value, Some(tpe), bodyEnv)}", s"$target = ${target}__next")
        }
        val iteration = testLines ++ exit ++ bodyLines ++ next.map(_._1) ++ next.map(_._2)
        (lines ++ declarations ++ List("for {") ++ indent(iteration) ++ List("}") ++ targets.map(t => s"_ = $t"), loopEnv)
    }

  private def declareNames(names: List[String], types: List[FormosaType], env: Env): Env =
    names.zip(types).foldLeft(env) { case (current, (name, tpe)) =>
      val (goName, named) = freshName(name, current)
      named.copy(names = named.names + (name -> goName), types = named.types + (name -> tpe))
    }

  private def branchTypes(yes: OrderedBlock, no: OrderedBlock, env: Env): List[FormosaType] =
    def types(block: OrderedBlock): List[FormosaType] =
      val (_, scope) = inferStatements(block.statements, env)
      block.values.map(inferAtomType(_, None, scope))
    types(yes).zip(types(no)).map { (left, right) =>
      if left != right then
        sys.error(s"A variable has type '${left.render}' after one branch and '${right.render}' after the other")
      left
    }

  private def checkUpdate(value: OrderedAtom, expected: FormosaType, env: Env): Unit =
    val actual = inferAtomType(value, Some(expected), env)
    if actual != expected then
      sys.error(s"Loop variable type mismatch: expected '${expected.render}', got '${actual.render}'")

  private def emitBlock(block: OrderedBlock, targets: List[String], types: List[FormosaType], env: Env): List[String] =
    val (lines, scope) = emitStatements(block.statements, env)
    lines ++ block.values.zip(targets).zip(types).map { case ((value, target), tpe) =>
      s"$target = ${renderAtom(value, Some(tpe), scope)}"
    }

  private def callableOutputType(name: String, env: Env): FormosaType =
    env.blockDefs
      .get(name)
      .map(_.output.tpe)
      .orElse(env.builtinDefs.get(name).map(_.output.tpe))
      .orElse(env.generatedDefs.get(name).map(_.output.tpe))
      .orElse(env.allFlows.get(name).map(_.output.tpe))
      .getOrElse(sys.error(s"Unknown callable '$name' during structured codegen"))

  private def callableInputPorts(name: String, env: Env): List[Port] =
    env.blockDefs
      .get(name)
      .map(_.inputs)
      .orElse(env.builtinDefs.get(name).map(_.inputs))
      .orElse(env.generatedDefs.get(name).map(_.inputs))
      .orElse(env.allFlows.get(name).map(_.inputs))
      .getOrElse(sys.error(s"Unknown callable '$name' during structured codegen"))

  private def lookupStructFieldType(structType: FormosaType, field: String, env: Env): FormosaType =
    structType match
      case FormosaType.Named(name) =>
        env.structMap
          .get(name)
          .flatMap(_.fields.find(_.name == field).map(_.tpe))
          .getOrElse(sys.error(s"Struct '$name' has no field '$field'"))
      case other =>
        sys.error(s"Field access requires a struct type, got '${other.render}'")

  private def freshName(base: String, env: Env): (String, Env) =
    val sanitizedBase = sanitizeName(base)
    if !env.usedNames.contains(sanitizedBase) then (sanitizedBase, env.copy(usedNames = env.usedNames + sanitizedBase))
    else
      var idx = 1
      var candidate = s"${sanitizedBase}_$idx"
      while env.usedNames.contains(candidate) do
        idx += 1
        candidate = s"${sanitizedBase}_$idx"
      (candidate, env.copy(usedNames = env.usedNames + candidate))

  private def isSupportedMatchScalarType(tpe: FormosaType): Boolean = tpe match
    case _: FormosaType.Finite => true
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
      case _ => None

  private def inferMatchComparableType(left: OrderedAtom, right: OrderedAtom, env: Env): FormosaType =
    val leftType = inferAtomType(left, None, env)
    val rightType = inferAtomType(right, None, env)
    if !isSupportedMatchScalarType(leftType) then
      sys.error(s"Match supports only int, long, double, bool, and string scrutinees, got '${leftType.render}'")
    comparableMatchType(leftType, rightType).getOrElse {
      sys.error(s"Match case type mismatch: cannot compare '${leftType.render}' with '${rightType.render}'")
    }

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
          case Nil         => sys.error(s"Could not infer struct literal type from fields {${fields.map(_._1).mkString(", ")}}")
          case many        => sys.error(s"Struct literal is ambiguous between types: ${many.sorted.mkString(", ")}")

  private def inferArrayLiteralType(
      items: List[OrderedAtom],
      expectedType: Option[FormosaType],
      env: Env
  ): FormosaType =
    expectedType match
      case Some(list @ FormosaType.ListOf(elementType)) =>
        items.foreach { item =>
          val tpe = inferAtomType(item, Some(elementType), env)
          if tpe != elementType then sys.error(s"A ${list.render} can't hold ${tpe.render}")
        }
        list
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
        if items.isEmpty then sys.error("Could not infer empty array literal type without an expected type. Write a type for an empty list, such as list<int>[]")
        val elementType = inferAtomType(items.head, None, env)
        items.tail.foreach { item =>
          val itemType = inferAtomType(item, Some(elementType), env)
          if itemType != elementType then
            sys.error(
              s"Array literal elements must share one type, got '${elementType.render}' and '${itemType.render}'"
            )
        }
        FormosaType.Array(elementType, items.length)

  private def inferAtomType(atom: OrderedAtom, expectedType: Option[FormosaType], env: Env): FormosaType = atom match
    case OrderedAtom.Var(name) =>
      env.types.getOrElse(name, sys.error(s"Unknown variable '$name' during structured codegen"))
    case OrderedAtom.Literal(value) =>
      literalType(value)
    case OrderedAtom.Equal(left, right) =>
      inferMatchComparableType(left, right, env)
      FormosaType.Bool
    case OrderedAtom.Binary(op, left, right) =>
      op.resultType(operandType(op, left, right, env)).fold(sys.error, identity)
    case OrderedAtom.Negate(arg) =>
      val tpe = inferAtomType(arg, None, env)
      if !isNumeric(tpe) then sys.error(s"Operator '-' supports numbers, found ${tpe.render}")
      tpe
    case OrderedAtom.Text(_) => FormosaType.String
    case OrderedAtom.Struct(fields, tpe) =>
      inferStructLiteralType(fields, tpe.orElse(expectedType), env)
    case OrderedAtom.Field(target, name) =>
      inferAtomType(target, None, env) match
        case _: (FormosaType.ListOf | FormosaType.Array) if name == "length" => FormosaType.Int32
        case tpe => lookupStructFieldType(tpe, name, env)
    case OrderedAtom.Array(items, element) =>
      inferArrayLiteralType(items, element.map(FormosaType.ListOf(_)).orElse(expectedType), env)
    case OrderedAtom.Part(target, count, _) =>
      if inferAtomType(count, Some(FormosaType.Int32), env) != FormosaType.Int32 then sys.error("Item count must be int")
      inferAtomType(target, None, env)
    case OrderedAtom.Index(target, index, _) =>
      if inferAtomType(index, Some(FormosaType.Int32), env) != FormosaType.Int32 then sys.error("Array index must be int")
      inferAtomType(target, None, env) match
        case FormosaType.Array(elementType, _) => elementType
        case FormosaType.ListOf(elementType)   => elementType
        case other                             => sys.error(s"Indexing requires an array or list type, got '${other.render}'")

  /** Shared operand type. Block tests keep literals as written, so an integer literal may still need widening. */
  private def operandType(op: FlowOperator, left: OrderedAtom, right: OrderedAtom, env: Env): FormosaType =
    val leftType = inferAtomType(left, None, env)
    val rightType = inferAtomType(right, None, env)
    if leftType == rightType then leftType
    else if literalWidens(left, rightType) then rightType
    else if literalWidens(right, leftType) then leftType
    else
      sys.error(
        s"Both sides of '${op.token}' must have the same type, found ${leftType.render} and ${rightType.render}"
      )

  private def literalWidens(atom: OrderedAtom, target: FormosaType): Boolean = atom match
    case OrderedAtom.Literal(value) => FlowOperator.widen(value, target).isDefined
    case _                          => false

  private def renderBinary(op: FlowOperator, left: OrderedAtom, right: OrderedAtom, env: Env): String =
    val tpe = operandType(op, left, right, env)
    val goType = mapType(tpe)
    val l = renderAtom(left, Some(tpe), env)
    val r = renderAtom(right, Some(tpe), env)
    val nonzero = right match
      case OrderedAtom.Literal(FlowLiteral.Int32(n)) => n != 0
      case OrderedAtom.Literal(FlowLiteral.Int64(n)) => n != 0
      case _                                         => false
    op match
      case _ if tpe.isInstanceOf[FormosaType.ListOf] =>
        if env.indexOwner.isDefined then s"__formosa_join($l, $r...)" else s"append(append($goType{}, $l...), $r...)"
      case FlowOperator.Div | FlowOperator.Mod if !nonzero =>
        s"func(a, b $goType) $goType { if b == 0 { return 0 }; return a ${op.token} b }($l, $r)"
      case _ if op.arithmetic && (tpe == FormosaType.Float32 || tpe == FormosaType.Float64) =>
        // The conversion rounds each step, so Go cannot fuse operations on some processors.
        s"$goType($l ${op.token} $r)"
      case _ => s"($l ${op.token} $r)"

  /** Decimals never use an exponent and have the fewest digits that read back as the same value. */
  private def renderText(arg: OrderedAtom, env: Env): String =
    val value = renderAtom(arg, None, env)
    inferAtomType(arg, None, env) match
      case FormosaType.String  => value
      case FormosaType.Bool    => s"strconv.FormatBool($value)"
      case FormosaType.Int32   => s"strconv.FormatInt(int64($value), 10)"
      case FormosaType.Int64   => s"strconv.FormatInt($value, 10)"
      case FormosaType.Float32 => s"strconv.FormatFloat(float64($value), 'f', -1, 32)"
      case FormosaType.Float64 => s"strconv.FormatFloat($value, 'f', -1, 64)"
      case other               => sys.error(s"f\"...\" accepts numbers, bool and string in braces, found ${other.render}")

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
        val inputPorts = callableInputPorts(callee, env)
        args.zipAll(inputPorts, null, null).foreach {
          case (arg, port) if arg != null && port != null =>
            val argType = inferAtomType(arg, Some(port.tpe), env)
            // Block tests keep literals as written. Rendering converts them to the parameter type.
            if argType != port.tpe && !literalWidens(arg, port.tpe) then
              sys.error(s"Call to '$callee' expected '${port.tpe.render}' for '${port.name}', got '${argType.render}'")
          case _ => ()
        }
        callableOutputType(callee, env)
      case OrderedValue.Yield(inner) =>
        env.loop match
          case Some(loopCtx) =>
            val resultType = inferValueType(inner, Some(loopCtx.resultType), env)
            if resultType != loopCtx.resultType then
              sys.error(s"Loop yield type mismatch: expected '${loopCtx.resultType.render}', got '${resultType.render}'")
            loopCtx.resultType
          case None => sys.error("'yield' is only valid inside loop code generation")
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
          case None => sys.error("'recur' is only valid inside loop code generation")
      case OrderedValue.Condition(cond, thenBranch, elseBranch, requireUnitResult) =>
        val condType = inferAtomType(cond, Some(FormosaType.Bool), env)
        if condType != FormosaType.Bool then sys.error(s"If condition must be bool, got '${condType.render}'")
        val branchExpected = if requireUnitResult then Some(FormosaType.Unit) else expectedType
        val thenType = inferRegionType(thenBranch, branchExpected, env)
        val elseType =
          inferRegionType(elseBranch, if requireUnitResult then Some(FormosaType.Unit) else Some(thenType), env)
        if thenType != elseType then sys.error(s"If branches must agree, got '${thenType.render}' and '${elseType.render}'")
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
        if loopType == LoopRecurTypePlaceholder then sys.error("Could not infer loop result type from recur-only loop body")
        loopType

  private def inferStatements(statements: List[OrderedStmt], env: Env): (List[FormosaType], Env) =
    statements.foldLeft((List.empty[FormosaType], env)) {
      case ((types, currentEnv), OrderedStmt.Let(OrderedBinding(name, value))) =>
        val valueType = inferValueType(value, None, currentEnv)
        (types :+ valueType, currentEnv.copy(types = currentEnv.types + (name -> valueType)))
      case ((types, currentEnv), OrderedStmt.Discard(_)) =>
        (types, currentEnv)
      case ((types, currentEnv), OrderedStmt.Branch(names, _, yes, no)) =>
        (types, currentEnv.copy(types = currentEnv.types ++ names.zip(branchTypes(yes, no, currentEnv))))
      case ((types, currentEnv), OrderedStmt.Repeat(bindings, _, _, _)) =>
        val updated = bindings.map(b => b.name -> inferAtomType(b.initialValue, None, currentEnv))
        (types, currentEnv.copy(types = currentEnv.types ++ updated))
    }

  private def renderAtom(atom: OrderedAtom, expectedType: Option[FormosaType], env: Env): String =
    val actualType = inferAtomType(atom, expectedType, env)
    val rendered = atom match
      case OrderedAtom.Var(name) =>
        env.names.getOrElse(name, sys.error(s"Unknown variable '$name' during structured codegen"))
      case OrderedAtom.Literal(value) =>
        literalToGo(value)
      case OrderedAtom.Equal(left, right) =>
        inferMatchComparableType(left, right, env) match
          case commonType => s"(${renderAtom(left, Some(commonType), env)} == ${renderAtom(right, Some(commonType), env)})"
      case OrderedAtom.Binary(op, left, right) => renderBinary(op, left, right, env)
      case OrderedAtom.Negate(arg)             => s"(-${renderAtom(arg, None, env)})"
      case OrderedAtom.Text(arg)               => renderText(arg, env)
      case OrderedAtom.Struct(fields, tpe) =>
        val structType = inferStructLiteralType(fields, tpe.orElse(expectedType), env)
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
            s"${fieldName(field.name)}: $rendered"
          }
          .mkString(", ")
        s"${sanitizeTypeName(structName)}{$initializers}"
      case OrderedAtom.Field(target, name) =>
        val targetType = inferAtomType(target, None, env)
        val value = renderAtom(target, Some(targetType), env)
        targetType match
          case _: (FormosaType.ListOf | FormosaType.Array) => s"int32(len($value))"
          case _                                           => s"$value.${fieldName(name)}"
      case OrderedAtom.Array(items, _) =>
        val elementType = actualType match
          case FormosaType.Array(element, _) => element
          case FormosaType.ListOf(element)   => element
          case other                         => sys.error(s"Expected an array or list type, got '${other.render}'")
        s"${mapType(actualType)}{${items.map(renderAtom(_, Some(elementType), env)).mkString(", ")}}"
      case OrderedAtom.Part(target, count, keep) =>
        val list = mapType(actualType)
        val part = if keep then "v[:n]" else "v[n:]"
        val limited = s"func(v $list, n int32) $list { n = max(0, min(n, int32(len(v)))); return $part }"
        s"$limited(${renderAtom(target, Some(actualType), env)}, ${renderAtom(count, Some(FormosaType.Int32), env)})"
      case OrderedAtom.Index(target, index, source) =>
        inferAtomType(target, None, env) match
          case arrayType: FormosaType.Array =>
            val position = renderIndex(index, arrayType.size, source, env)
            s"${renderAtom(target, Some(arrayType), env)}[$position]"
          case list: FormosaType.ListOf =>
            val items = renderAtom(target, Some(list), env)
            val position = renderAtom(index, Some(FormosaType.Int32), env)
            env.indexOwner match
              case Some(owner) => s"__formosa_item($items, $position, ${quoteGoString(renderPlace(source, owner))})"
              case None        => s"$items[$position]"
          case other =>
            sys.error(s"Indexing requires an array or list type, got '${other.render}'")
    maybeCast(rendered, actualType, expectedType)

  private def renderArguments(callee: String, args: List[OrderedAtom], env: Env): String =
    callableInputPorts(callee, env)
      .zip(args)
      .map { (port, arg) =>
        val value = renderAtom(arg, Some(port.tpe), env)
        // Block code isn't generated here, and it can change its arguments.
        if env.blockDefs.contains(callee) then copyLists(value, port.tpe, env.structMap) else value
      }
      .mkString(", ")

  private def renderIndex(index: OrderedAtom, size: Int, source: Option[SourceRef], env: Env): String =
    val rendered = renderAtom(index, Some(FormosaType.Int32), env)
    val known = index match
      case OrderedAtom.Literal(FlowLiteral.Int32(n)) => n >= 0 && n < size
      case _                                         => false
    env.indexOwner match
      case Some(owner) if !known =>
        s"__formosa_index($rendered, $size, ${quoteGoString(renderPlace(source, owner))})"
      case _ => rendered

  private def renderPlace(source: Option[SourceRef], owner: String): String =
    source.fold(owner)(ref => s"${displayPath(ref.path)}:${ref.line}")

  /** Relative to the working directory where possible, so that builds do not depend on where a project is stored. */
  private def displayPath(path: String): String =
    val root = Path.of("").toAbsolutePath
    val file = root.resolve(path).normalize
    if file.startsWith(root) then root.relativize(file).toString.replace('\\', '/') else path

  private def maybeCast(expr: String, actualType: FormosaType, expectedType: Option[FormosaType]): String =
    expectedType match
      case Some(expected) if expected != actualType && isNumeric(actualType) && isNumeric(expected) =>
        s"${mapType(expected)}($expr)"
      case _ => expr

  private def isNumeric(tpe: FormosaType): Boolean = tpe match
    case FormosaType.Int32 | FormosaType.Int64 | FormosaType.Float32 | FormosaType.Float64 => true
    case _                                                                                 => false

  private def indent(lines: List[String], level: Int = 1): List[String] =
    val prefix = "  " * level
    lines.map(line => if line.isBlank then line else prefix + line)

  private def emitIfElse(condExpr: String, thenLines: List[String], elseLines: List[String]): List[String] =
    List(s"if $condExpr {") ++ indent(thenLines) ++ List("} else {") ++ indent(elseLines) ++ List("}")

  private def emitRegionIntoBody(
      region: OrderedRegion,
      targetVar: String,
      targetType: FormosaType,
      env: Env
  ): List[String] =
    val (stmtLines, regionEnv) = emitStatements(region.statements, env)
    val resultLines = emitValueInto(region.result, targetVar, targetType, regionEnv, declare = false)
    stmtLines ++ resultLines

  private def emitRegionDiscardBody(region: OrderedRegion, env: Env): List[String] =
    val (stmtLines, regionEnv) = emitStatements(region.statements, env)
    val resultLines = emitDiscard(region.result, regionEnv)
    stmtLines ++ resultLines

  private def emitLoopControl(value: OrderedValue, env: Env): List[String] =
    env.loop match
      case None => sys.error("Internal error: loop control emission outside loop")
      case Some(loopCtx) =>
        value match
          case OrderedValue.Yield(inner) =>
            val exitLines =
              if loopCtx.resultType == FormosaType.Unit then emitDiscard(inner, env.copy(loop = None))
              else emitValueInto(inner, loopCtx.resultVar, loopCtx.resultType, env.copy(loop = None), declare = false)
            exitLines ++ List("break")
          case OrderedValue.Recur(args) =>
            val renderedArgs = args.zip(loopCtx.bindingTypes).zipWithIndex.map { case ((arg, argType), idx) =>
              val tempName = s"${loopCtx.bindingVars(idx)}__next"
              // A short declaration would infer Go int for a literal and lose the carried width.
              val decl = s"var $tempName ${mapType(argType)} = ${renderAtom(arg, Some(argType), env)}"
              (decl, s"${loopCtx.bindingVars(idx)} = $tempName")
            }
            renderedArgs.map(_._1) ++ renderedArgs.map(_._2) ++ List("continue")
          case OrderedValue.Condition(cond, thenBranch, elseBranch, _) =>
            val condExpr = renderAtom(cond, Some(FormosaType.Bool), env)
            emitIfElse(condExpr, emitControlBranchBody(thenBranch, env), emitControlBranchBody(elseBranch, env))
          case other =>
            sys.error(s"Loop body must terminate with yield/recur, found '$other'")

  private def emitControlBranchBody(region: OrderedRegion, env: Env): List[String] =
    val (stmtLines, regionEnv) = emitStatements(region.statements, env)
    val resultLines = emitLoopControl(region.result, regionEnv)
    stmtLines ++ resultLines

  private def emitDiscard(value: OrderedValue, env: Env): List[String] = value match
    case OrderedValue.Atom(atom) =>
      val atomType = inferAtomType(atom, None, env)
      if atomType == FormosaType.Unit then Nil else List(s"_ = ${renderAtom(atom, Some(atomType), env)}")
    case OrderedValue.Call(_, callee, args) =>
      val retType = callableOutputType(callee, env)
      val goName = env.callableName(callee)
      val argExprs = renderArguments(callee, args, env)
      if retType == FormosaType.Unit then List(s"$goName($argExprs)")
      else List(s"_ = $goName($argExprs)")
    case OrderedValue.Condition(_, _, _, _) | OrderedValue.Loop(_, _) =>
      val tmpType = inferValueType(value, None, env)
      if tmpType == FormosaType.Unit then
        value match
          case OrderedValue.Condition(cond, thenBranch, elseBranch, _) =>
            val condExpr = renderAtom(cond, Some(FormosaType.Bool), env)
            emitIfElse(condExpr, emitRegionDiscardBody(thenBranch, env), emitRegionDiscardBody(elseBranch, env))
          case OrderedValue.Loop(bindings, body) =>
            val (bindingDecls, loopEnv) = renderLoopBindings(bindings, env)
            val loopBindingVars = bindings.map(binding => loopEnv.names(binding.name))
            val loopBindingTypes = bindings.map(binding => loopEnv.types(binding.name))
            val loopCtx = loopEnv.copy(loop = Some(LoopContext(loopBindingVars, loopBindingTypes, "", FormosaType.Unit)))
            val (bodyStmtLines, bodyEnv) = emitStatements(body.statements, loopCtx)
            val controlLines = emitLoopControl(body.result, bodyEnv)
            bindingDecls ++ List("for {") ++ indent(bodyStmtLines ++ controlLines) ++ List("}")
          case _ => Nil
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
    def assign(expr: String): List[String] =
      if declare then List(s"var $targetVar ${mapType(targetType)} = $expr") else List(s"$targetVar = $expr")

    value match
      case OrderedValue.Atom(atom) =>
        assign(renderAtom(atom, Some(targetType), env))
      case OrderedValue.Call(_, callee, args) =>
        val goName = env.callableName(callee)
        val argExprs = renderArguments(callee, args, env)
        assign(s"$goName($argExprs)")
      case OrderedValue.Condition(cond, thenBranch, elseBranch, _) =>
        val condExpr = renderAtom(cond, Some(FormosaType.Bool), env)
        val decl = if declare then List(s"var $targetVar ${mapType(targetType)}") else Nil
        decl ++ emitIfElse(
          condExpr,
          emitRegionIntoBody(thenBranch, targetVar, targetType, env),
          emitRegionIntoBody(elseBranch, targetVar, targetType, env)
        )
      case OrderedValue.Loop(bindings, body) =>
        val decl = if declare then List(s"var $targetVar ${mapType(targetType)}") else Nil
        val (bindingDecls, loopEnv) = renderLoopBindings(bindings, env)
        val loopBindingVars = bindings.map(binding => loopEnv.names(binding.name))
        val loopBindingTypes = bindings.map(binding => loopEnv.types(binding.name))
        val loopCtx = loopEnv.copy(loop = Some(LoopContext(loopBindingVars, loopBindingTypes, targetVar, targetType)))
        val (bodyStmtLines, bodyEnv) = emitStatements(body.statements, loopCtx)
        val controlLines = emitLoopControl(body.result, bodyEnv)
        decl ++ bindingDecls ++ List("for {") ++ indent(bodyStmtLines ++ controlLines) ++ List("}")
      case OrderedValue.Yield(_) | OrderedValue.Recur(_) =>
        emitLoopControl(value, env)

  private def renderLoopBindings(bindings: List[OrderedLoopBinding], env: Env): (List[String], Env) =
    bindings.foldLeft((List.empty[String], env)) {
      case ((lines, currentEnv), binding) =>
        val bindingType = inferAtomType(binding.initialValue, None, currentEnv)
        val (goName, namedEnv) = freshName(binding.name, currentEnv)
        val nextEnv = namedEnv.copy(
          names = namedEnv.names + (binding.name -> goName),
          types = namedEnv.types + (binding.name -> bindingType)
        )
        val declLine = s"var $goName ${mapType(bindingType)} = ${renderAtom(binding.initialValue, Some(bindingType), currentEnv)}"
        (lines :+ declLine, nextEnv)
    }
