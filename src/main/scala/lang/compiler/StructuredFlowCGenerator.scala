package lang.compiler

import lang.*
import lang.FormosaTypeMapping.{literalToC, literalType, mapType}
import lang.source.SourceTemplateEngine
import prompt.CGenerationPrompt

/** Emits C for the ordered structured flow IR.
  *
  * This generator is the primary backend for expression-oriented flows. It preserves ordered evaluation, emits
  * structured C for value-producing `if` expressions and loop-carried `loop` expressions, resolves block/builtin/flow
  * signatures, and performs the local type checks needed to render struct literals, field access, `yield`, and `recur`.
  */
object StructuredFlowCGenerator:
  private val LoopRecurTypePlaceholder = "<loop-recur>"

  private final case class LoopContext(bindingVars: List[String], bindingTypes: List[String], resultVar: String, resultType: String)
  private final case class Env(
      names: Map[String, String],
      types: Map[String, String],
      usedNames: Set[String],
      structNames: Set[String],
      structMap: Map[String, StructDef],
      blockDefs: Map[String, BlockDef],
      builtinDefs: Map[String, BuiltinDef],
      allFlows: Map[String, OrderedFlow],
      loop: Option[LoopContext]
  )

  private def callableOutputType(name: String, env: Env): String =
    env.blockDefs.get(name).map(_.output.tpe)
      .orElse(env.builtinDefs.get(name).map(_.output.tpe))
      .orElse(env.allFlows.get(name).map(_.output.tpe))
      .getOrElse(sys.error(s"Unknown callable '$name' during structured codegen"))

  private def callableInputPorts(name: String, env: Env): List[Port] =
    env.blockDefs.get(name).map(_.inputs)
      .orElse(env.builtinDefs.get(name).map(_.inputs))
      .orElse(env.allFlows.get(name).map(_.inputs))
      .getOrElse(sys.error(s"Unknown callable '$name' during structured codegen"))

  private def lookupStructFieldType(structType: String, fieldName: String, env: Env): String =
    env.structMap
      .get(structType)
      .flatMap(_.fields.find(_.name == fieldName).map(_.tpe))
      .getOrElse(sys.error(s"Struct '$structType' has no field '$fieldName'"))

  private def equalTypes(left: String, right: String): Boolean =
    left == right

  private def freshName(base: String, env: Env): (String, Env) =
    val sanitizedBase = CGenerationPrompt.sanitizeName(base)
    if !env.usedNames.contains(sanitizedBase) then
      (sanitizedBase, env.copy(usedNames = env.usedNames + sanitizedBase))
    else
      var idx = 1
      var candidate = s"${sanitizedBase}_$idx"
      while env.usedNames.contains(candidate) do
        idx += 1
        candidate = s"${sanitizedBase}_$idx"
      (candidate, env.copy(usedNames = env.usedNames + candidate))

  private def inferStructLiteralType(fields: List[(String, OrderedAtom)], expectedType: Option[String], env: Env): String =
    def isCompatibleWith(structDef: StructDef): Boolean =
      val structFields = structDef.fields.map(_.name).toSet
      val literalFields = fields.map(_._1).toSet
      structFields == literalFields &&
      fields.forall { case (name, atom) =>
        val fieldType = lookupStructFieldType(structDef.name, name, env)
        equalTypes(inferAtomType(atom, Some(fieldType), env), fieldType)
      }

    expectedType match
      case Some(tpe) if env.structMap.contains(tpe) =>
        val structDef = env.structMap(tpe)
        if !isCompatibleWith(structDef) then sys.error(s"Struct literal does not match expected type '$tpe'")
        tpe
      case Some(tpe) =>
        sys.error(s"Expected struct type for struct literal, got '$tpe'")
      case None =>
        val matches = env.structMap.values.filter(isCompatibleWith).map(_.name).toList
        matches match
          case only :: Nil => only
          case Nil         => sys.error(s"Could not infer struct literal type from fields {${fields.map(_._1).mkString(", ")}}")
          case many        => sys.error(s"Struct literal is ambiguous between types: ${many.sorted.mkString(", ")}")

  private def inferAtomType(atom: OrderedAtom, expectedType: Option[String], env: Env): String = atom match
    case OrderedAtom.Var(name) =>
      env.types.getOrElse(name, sys.error(s"Unknown variable '$name' during structured codegen"))
    case OrderedAtom.Literal(value) =>
      literalType(value)
    case OrderedAtom.StructLiteral(fields) =>
      inferStructLiteralType(fields, expectedType, env)
    case OrderedAtom.Field(target, name) =>
      val structType = inferAtomType(target, None, env)
      lookupStructFieldType(structType, name, env)

  private def inferRegionType(region: OrderedRegion, expectedType: Option[String], env: Env): String =
    val (_, regionEnv) = inferStatements(region.statements, env)
    inferValueType(region.result, expectedType, regionEnv)

  private def inferLoopControlType(value: OrderedValue, expectedType: Option[String], env: Env, loopBindingTypes: List[String]): String =
    value match
      case OrderedValue.Yield(inner) =>
        inferValueType(inner, expectedType, env)
      case OrderedValue.Recur(args) =>
        if args.length != loopBindingTypes.length then
          sys.error(s"Loop recur expects ${loopBindingTypes.length} argument(s), got ${args.length}")
        args.zip(loopBindingTypes).foreach { case (arg, expected) =>
          val argType = inferAtomType(arg, Some(expected), env)
          if !equalTypes(argType, expected) then
            sys.error(s"Loop recur argument type mismatch: expected '$expected', got '$argType'")
        }
        expectedType.getOrElse(LoopRecurTypePlaceholder)
      case OrderedValue.IfThenElse(cond, thenBranch, elseBranch) =>
        val condType = inferAtomType(cond, Some("bool"), env)
        if condType != "bool" then sys.error(s"If condition must be bool, got '$condType'")
        val thenType = inferLoopControlRegionType(thenBranch, expectedType, env, loopBindingTypes)
        val elseExpected =
          if thenType == LoopRecurTypePlaceholder then expectedType else Some(thenType)
        val elseType = inferLoopControlRegionType(elseBranch, elseExpected, env, loopBindingTypes)
        val resolvedType =
          if thenType == LoopRecurTypePlaceholder then elseType
          else if elseType == LoopRecurTypePlaceholder then thenType
          else if equalTypes(thenType, elseType) then thenType
          else sys.error(s"If branches in loop control must agree, got '$thenType' and '$elseType'")
        if resolvedType == LoopRecurTypePlaceholder then
          sys.error(s"If branches in loop control must agree, got '$thenType' and '$elseType'")
        resolvedType
      case other =>
        sys.error(s"Loop body must terminate with yield/recur, found '$other'")

  private def inferLoopControlRegionType(region: OrderedRegion, expectedType: Option[String], env: Env, loopBindingTypes: List[String]): String =
    val (_, regionEnv) = inferStatements(region.statements, env)
    inferLoopControlType(region.result, expectedType, regionEnv, loopBindingTypes)

  private def inferValueType(value: OrderedValue, expectedType: Option[String], env: Env): String = value match
    case OrderedValue.Atom(atom) =>
      inferAtomType(atom, expectedType, env)
    case OrderedValue.Call(_, callee, args) =>
      val inputPorts = callableInputPorts(callee, env)
      args.zipAll(inputPorts, null, null).foreach {
        case (arg, port) if arg != null && port != null =>
          val argType = inferAtomType(arg, Some(port.tpe), env)
          if !equalTypes(argType, port.tpe) then
            sys.error(s"Call to '$callee' expected '${port.tpe}' for '${port.name}', got '$argType'")
        case _ => ()
      }
      callableOutputType(callee, env)
    case OrderedValue.Yield(inner) =>
      env.loop match
        case Some(loopCtx) =>
          val resultType = inferValueType(inner, Some(loopCtx.resultType), env)
          if !equalTypes(resultType, loopCtx.resultType) then
            sys.error(s"Loop yield type mismatch: expected '${loopCtx.resultType}', got '$resultType'")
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
            if !equalTypes(argType, expected) then
              sys.error(s"Loop recur argument type mismatch: expected '$expected', got '$argType'")
          }
          loopCtx.resultType
        case None =>
          sys.error("'recur' is only valid inside loop code generation")
    case OrderedValue.IfThenElse(cond, thenBranch, elseBranch) =>
      val condType = inferAtomType(cond, Some("bool"), env)
      if condType != "bool" then sys.error(s"If condition must be bool, got '$condType'")
      val thenType = inferRegionType(thenBranch, expectedType, env)
      val elseType = inferRegionType(elseBranch, Some(thenType), env)
      if !equalTypes(thenType, elseType) then sys.error(s"If branches must agree, got '$thenType' and '$elseType'")
      thenType
    case OrderedValue.Loop(bindings, body) =>
      val (loopEnv, bindingTypes) = bindings.foldLeft((env, List.empty[String])) { case ((currentEnv, types), binding) =>
        val bindingType = inferAtomType(binding.initialValue, None, currentEnv)
        val nextEnv = currentEnv.copy(types = currentEnv.types + (binding.name -> bindingType))
        (nextEnv, types :+ bindingType)
      }
      val loopType = inferLoopControlRegionType(body, expectedType, loopEnv, bindingTypes)
      if loopType == LoopRecurTypePlaceholder then
        sys.error("Could not infer loop result type from recur-only loop body")
      loopType

  private def inferStatements(statements: List[OrderedStmt], env: Env): (List[String], Env) =
    statements.foldLeft((List.empty[String], env)) {
      case ((types, currentEnv), OrderedStmt.Let(OrderedBinding(name, value))) =>
        val valueType = inferValueType(value, None, currentEnv)
        (types :+ valueType, currentEnv.copy(types = currentEnv.types + (name -> valueType)))
      case ((types, currentEnv), OrderedStmt.Discard(_)) =>
        (types, currentEnv)
    }

  private def renderAtom(atom: OrderedAtom, expectedType: Option[String], env: Env): String = atom match
    case OrderedAtom.Var(name) =>
      env.names.getOrElse(name, sys.error(s"Unknown variable '$name' during structured codegen"))
    case OrderedAtom.Literal(value) =>
      literalToC(value)
    case OrderedAtom.StructLiteral(fields) =>
      val structType = inferStructLiteralType(fields, expectedType, env)
      val fieldValues = fields.toMap
      val initializers = env.structMap(structType).fields.map { field =>
        val rendered = renderAtom(fieldValues.getOrElse(field.name, sys.error(s"Missing field '${field.name}'")), Some(field.tpe), env)
        s".${field.name} = $rendered"
      }.mkString(", ")
      s"(($structType){ $initializers })"
    case OrderedAtom.Field(target, name) =>
      val targetType = inferAtomType(target, None, env)
      s"(${renderAtom(target, Some(targetType), env)}).$name"

  private def indent(lines: List[String], level: Int = 1): List[String] =
    val prefix = "  " * level
    lines.map(line => if line.isBlank then line else prefix + line)

  private def emitStatements(statements: List[OrderedStmt], env: Env): (List[String], Env) =
    statements.foldLeft((List.empty[String], env)) {
      case ((lines, currentEnv), OrderedStmt.Let(OrderedBinding(name, value))) =>
        val valueType = inferValueType(value, None, currentEnv)
        val (cName, namedEnv) = freshName(name, currentEnv)
        val emitEnv = namedEnv.copy(names = namedEnv.names + (name -> cName), types = namedEnv.types + (name -> valueType))
        val stmtLines = emitValueInto(value, cName, valueType, currentEnv.copy(names = namedEnv.names), declare = true)
        (lines ++ stmtLines, emitEnv)
      case ((lines, currentEnv), OrderedStmt.Discard(value)) =>
        (lines ++ emitDiscard(value, currentEnv), currentEnv)
    }

  private def emitRegionInto(region: OrderedRegion, targetVar: String, targetType: String, env: Env): List[String] =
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
              if loopCtx.resultType == "unit" then emitDiscard(inner, env.copy(loop = None))
              else emitValueInto(inner, loopCtx.resultVar, loopCtx.resultType, env.copy(loop = None), declare = false)
            exitLines ++ List("break;")
          case OrderedValue.Recur(args) =>
            val renderedArgs = args.zip(loopCtx.bindingTypes).zipWithIndex.map { case ((arg, argType), idx) =>
              val tempName = s"${loopCtx.bindingVars(idx)}__next"
              val decl = s"${mapType(argType, env.structNames)} $tempName = ${renderAtom(arg, Some(argType), env)};"
              (decl, s"${loopCtx.bindingVars(idx)} = $tempName;")
            }
            renderedArgs.map(_._1) ++ renderedArgs.map(_._2) ++ List("continue;")
          case OrderedValue.IfThenElse(cond, thenBranch, elseBranch) =>
            val condExpr = renderAtom(cond, Some("bool"), env)
            List(s"if ($condExpr)") ++ emitControlBranch(thenBranch, env) ++ List("else") ++ emitControlBranch(elseBranch, env)
          case other =>
            sys.error(s"Loop body must terminate with yield/recur, found '$other'")

  private def emitControlBranch(region: OrderedRegion, env: Env): List[String] =
    val (stmtLines, regionEnv) = emitStatements(region.statements, env)
    val resultLines = emitLoopControl(region.result, regionEnv)
    List("{") ++ indent(stmtLines ++ resultLines) ++ List("}")

  private def emitDiscard(value: OrderedValue, env: Env): List[String] = value match
    case OrderedValue.Atom(atom) =>
      val atomType = inferAtomType(atom, None, env)
      if atomType == "unit" then Nil else List(s"(void)(${renderAtom(atom, Some(atomType), env)});")
    case OrderedValue.Call(_, callee, args) =>
      val retType = callableOutputType(callee, env)
      val cName = CGenerationPrompt.sanitizeName(callee)
      val argExprs = callableInputPorts(callee, env).zip(args).map { case (port, arg) =>
        renderAtom(arg, Some(port.tpe), env)
      }.mkString(", ")
      if retType == "unit" then List(s"$cName($argExprs);")
      else List(s"(void)$cName($argExprs);")
    case OrderedValue.IfThenElse(_, _, _) | OrderedValue.Loop(_, _) =>
      val tmpType = inferValueType(value, None, env)
      if tmpType == "unit" then
        value match
          case OrderedValue.IfThenElse(cond, thenBranch, elseBranch) =>
            val condExpr = renderAtom(cond, Some("bool"), env)
            List(s"if ($condExpr)") ++ emitRegionDiscard(thenBranch, env) ++ List("else") ++ emitRegionDiscard(elseBranch, env)
          case OrderedValue.Loop(bindings, body) =>
            val (bindingDecls, loopEnv) = bindings.foldLeft((List.empty[String], env)) { case ((lines, currentEnv), binding) =>
              val bindingType = inferAtomType(binding.initialValue, None, currentEnv)
              val (cName, namedEnv) = freshName(binding.name, currentEnv)
              val nextEnv = namedEnv.copy(
                names = namedEnv.names + (binding.name -> cName),
                types = namedEnv.types + (binding.name -> bindingType)
              )
              val declLine = s"${mapType(bindingType, env.structNames)} $cName = ${renderAtom(binding.initialValue, Some(bindingType), currentEnv)};"
              (lines :+ declLine, nextEnv)
            }
            val loopBindingVars = bindings.map(binding => loopEnv.names(binding.name))
            val loopBindingTypes = bindings.map(binding => loopEnv.types(binding.name))
            val loopCtx = loopEnv.copy(loop = Some(LoopContext(loopBindingVars, loopBindingTypes, "", "unit")))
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

  private def emitValueInto(value: OrderedValue, targetVar: String, targetType: String, env: Env, declare: Boolean): List[String] =
    val cType = mapType(targetType, env.structNames)
    def assign(expr: String): List[String] =
      if declare then List(s"$cType $targetVar = $expr;") else List(s"$targetVar = $expr;")

    value match
      case OrderedValue.Atom(atom) =>
        assign(renderAtom(atom, Some(targetType), env))
      case OrderedValue.Call(_, callee, args) =>
        val cName = CGenerationPrompt.sanitizeName(callee)
        val argExprs = callableInputPorts(callee, env).zip(args).map { case (port, arg) =>
          renderAtom(arg, Some(port.tpe), env)
        }.mkString(", ")
        assign(s"$cName($argExprs)")
      case OrderedValue.IfThenElse(cond, thenBranch, elseBranch) =>
        val condExpr = renderAtom(cond, Some("bool"), env)
        val decl = if declare then List(s"$cType $targetVar;") else Nil
        decl ++ List(s"if ($condExpr)") ++ emitRegionInto(thenBranch, targetVar, targetType, env) ++ List("else") ++ emitRegionInto(elseBranch, targetVar, targetType, env)
      case OrderedValue.Loop(bindings, body) =>
        val decl = if declare then List(s"$cType $targetVar;") else Nil
        val (bindingDecls, loopEnv) = bindings.foldLeft((List.empty[String], env)) { case ((lines, currentEnv), binding) =>
          val bindingType = inferAtomType(binding.initialValue, None, currentEnv)
          val (cName, namedEnv) = freshName(binding.name, currentEnv)
          val nextEnv = namedEnv.copy(
            names = namedEnv.names + (binding.name -> cName),
            types = namedEnv.types + (binding.name -> bindingType)
          )
          val declLine = s"${mapType(bindingType, env.structNames)} $cName = ${renderAtom(binding.initialValue, Some(bindingType), currentEnv)};"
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

  private def renderFlowBody(flow: OrderedFlow, env: Env): (List[String], Env) =
    emitStatements(flow.statements, env)

  /** Renders the C translation unit containing the program `main` entrypoint for the selected Main flow. */
  def renderMain(
      flow: OrderedFlow,
      blockDefs: Map[String, BlockDef],
      builtinDefs: Map[String, BuiltinDef],
      allFlows: Map[String, OrderedFlow],
      structs: List[StructDef],
      includeTypes: String
  ): String =
    val structNames = structs.map(_.name).toSet
    val structMap = structs.map(s => s.name -> s).toMap
    val externs = SourceTemplateEngine.externDecls(OrderedFlow.getCalleeNames(flow).toList.sorted, blockDefs, allFlows, structNames, builtinDefs)
    val usageArgs = SourceTemplateEngine.renderUsageArgs(flow, structNames)
    val inputDecls = SourceTemplateEngine.renderInputDeclarations(flow, structNames)
    val initialEnv = Env(
      names = flow.inputs.map(port => port.name -> s"in_${port.name}").toMap,
      types = flow.inputs.map(port => port.name -> port.tpe).toMap,
      usedNames = flow.inputs.map(port => s"in_${port.name}").toSet,
      structNames = structNames,
      structMap = structMap,
      blockDefs = blockDefs,
      builtinDefs = builtinDefs,
      allFlows = allFlows,
      loop = None
    )
    val (statementLines, finalEnv) = renderFlowBody(flow, initialEnv)
    val output =
      if flow.output.tpe == "unit" then ""
      else
        val outVar = finalEnv.names.getOrElse(flow.output.name, sys.error(s"Flow '${flow.name}' never assigns '${flow.output.name}'"))
        SourceTemplateEngine.renderOutputStatement(flow.output, outVar, structMap)
    SourceTemplateEngine.renderMain(includeTypes, flow.inputs.size + 1, externs, usageArgs, inputDecls, statementLines.mkString("\n"), output)

  /** Renders a C translation unit for a non-Main Formosa flow callable by other generated code. */
  def renderFlow(
      flow: OrderedFlow,
      blockDefs: Map[String, BlockDef],
      builtinDefs: Map[String, BuiltinDef],
      allFlows: Map[String, OrderedFlow],
      structs: List[StructDef],
      includeTypes: String
  ): String =
    val structNames = structs.map(_.name).toSet
    val structMap = structs.map(s => s.name -> s).toMap
    val externs = SourceTemplateEngine.externDecls(OrderedFlow.getCalleeNames(flow).toList.sorted, blockDefs, allFlows, structNames, builtinDefs)
    val params = SourceTemplateEngine.getFlowParams(structNames, flow)
    val initialEnv = Env(
      names = flow.inputs.map(port => port.name -> s"in_${port.name}").toMap,
      types = flow.inputs.map(port => port.name -> port.tpe).toMap,
      usedNames = flow.inputs.map(port => s"in_${port.name}").toSet,
      structNames = structNames,
      structMap = structMap,
      blockDefs = blockDefs,
      builtinDefs = builtinDefs,
      allFlows = allFlows,
      loop = None
    )
    val (statementLines, finalEnv) = renderFlowBody(flow, initialEnv)
    val returnSrc =
      if flow.output.tpe == "unit" then None
      else Some(finalEnv.names.getOrElse(flow.output.name, sys.error(s"Flow '${flow.name}' never assigns '${flow.output.name}'")))
    SourceTemplateEngine.renderFlow(includeTypes, CGenerationPrompt.sanitizeName(flow.name), mapType(flow.output.tpe, structNames), params, externs, statementLines.mkString("\n"), returnSrc)
