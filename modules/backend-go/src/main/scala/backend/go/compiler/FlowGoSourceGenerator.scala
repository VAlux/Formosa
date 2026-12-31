package lang.compiler

import lang.*
import _root_.backend.go.FormosaGoTypeMapping.{copyLists, fieldName, literalToGo, literalType, mapType, quoteGoString, sanitizeName, sanitizeTypeName, textOf}
import lang.model.*
import lang.model.flow.Flow.{OrderedBinding, OrderedLoopBinding, OrderedRegion, StructDef}
import lang.model.flow.{FlowExpr, FlowLiteral, FlowOperator, OrderedFlow}

import java.nio.file.Path

/** Renders ordered statements as Go. Types come from the type checker through the ordered form. An error raised here is
  * therefore a mistake in the compiler, not in the program.
  */
object FlowGoSourceGenerator:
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
      assets: Map[String, StaticAssetDef],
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
      assets: Map[String, StaticAssetDef],
      builtinDefs: Map[String, BuiltinDef],
      allFlows: Map[String, OrderedFlow],
      generatedDefs: Map[String, GeneratedCallableDef] = Map.empty
  ): Env =
    // A local value such as `strings_length` can't hide the function of `strings.length`.
    val callables = assets.keys ++ builtinDefs.keys ++ allFlows.keys ++ generatedDefs.keys
    val prefixed = callables.filter(_.contains('.')).map(sanitizeName)
    Env(
      names = inputs.map(port => port.name -> s"in_${sanitizeName(port.name)}").toMap,
      types = inputs.map(port => port.name -> port.tpe).toMap,
      usedNames = inputs.map(port => s"in_${sanitizeName(port.name)}").toSet ++ packageNames ++ prefixed,
      structMap = structMap,
      assets = assets,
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

  /** Whether `tree`, a flow or its tests, needs the runtime file for `sortBy`. */
  def sorts(tree: Any): Boolean =
    var found = false
    TypeDependencies.visit(tree) { case _: OrderedAtom.Sorted | FlowExpr.Method(_, "sortBy", _, _, _) => found = true }
    found

  def emitStatements(statements: List[OrderedStmt], env: Env): (List[String], Env) =
    statements.foldLeft((List.empty[String], env)) {
      case ((lines, currentEnv), OrderedStmt.Let(binding @ OrderedBinding(name, value))) =>
        val valueType = binding.tpe
        val (goName, namedEnv) = freshName(name, currentEnv)
        val emitEnv =
          namedEnv.copy(names = namedEnv.names + (name -> goName), types = namedEnv.types + (name -> valueType))
        val stmtLines = emitValueInto(value, goName, valueType, currentEnv.copy(names = namedEnv.names), declare = true)
        (lines ++ stmtLines, reserveLoopNames(value, emitEnv))
      case ((lines, currentEnv), stmt @ OrderedStmt.Discard(value)) =>
        (lines ++ emitDiscard(value, stmt.tpe, currentEnv), reserveLoopNames(value, currentEnv))
      case ((lines, currentEnv), stmt @ OrderedStmt.Branch(names, cond, yes, no)) =>
        val types = stmt.types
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
        val types = bindings.map(_.tpe)
        val loopEnv = declareNames(bindings.map(_.name), types, currentEnv)
        val targets = bindings.map(b => loopEnv.names(b.name))
        val declarations = bindings.zip(targets).zip(types).map { case ((binding, target), tpe) =>
          s"var $target ${mapType(tpe)} = ${renderAtom(binding.initialValue, Some(tpe), currentEnv)}"
        }
        val (testLines, testEnv) = emitStatements(test, loopEnv)
        val exit = List(s"if !(${renderAtom(cond, Some(FormosaType.Bool), testEnv)}) {", "  break", "}")
        val (bodyLines, bodyEnv) = emitStatements(body.statements, loopEnv)
        val next = body.values.zip(targets).zip(types).map { case ((value, target), tpe) =>
          (s"var ${target}__next ${mapType(tpe)} = ${renderAtom(value, Some(tpe), bodyEnv)}", s"$target = ${target}__next")
        }
        val iteration = testLines ++ exit ++ bodyLines ++ next.map(_._1) ++ next.map(_._2)
        (lines ++ declarations ++ List("for {") ++ indent(iteration) ++ List("}") ++ targets.map(t => s"_ = $t"), loopEnv)
    }

  /** A loop declares its bindings next to the statement, so a later statement can't declare them again. */
  private def reserveLoopNames(value: OrderedValue, env: Env): Env = value match
    case OrderedValue.Loop(bindings, _) =>
      env.copy(usedNames = bindings.foldLeft(env)((current, b) => freshName(b.name, current)._2).usedNames)
    case _ => env

  private def declareNames(names: List[String], types: List[FormosaType], env: Env): Env =
    names.zip(types).foldLeft(env) { case (current, (name, tpe)) =>
      val (goName, named) = freshName(name, current)
      named.copy(names = named.names + (name -> goName), types = named.types + (name -> tpe))
    }

  private def emitBlock(block: OrderedBlock, targets: List[String], types: List[FormosaType], env: Env): List[String] =
    val (lines, scope) = emitStatements(block.statements, env)
    lines ++ block.values.zip(targets).zip(types).map { case ((value, target), tpe) =>
      s"$target = ${renderAtom(value, Some(tpe), scope)}"
    }

  private def internal(message: String): Nothing = sys.error(s"Internal error in Go generation: $message")

  private def callableOutputType(name: String, env: Env): FormosaType =
    env.assets
      .get(name)
      .map(_.output.tpe)
      .orElse(env.builtinDefs.get(name).map(_.output.tpe))
      .orElse(env.generatedDefs.get(name).map(_.output.tpe))
      .orElse(env.allFlows.get(name).map(_.output.tpe))
      .getOrElse(internal(s"unknown callable '$name'"))

  private def callableInputPorts(name: String, env: Env): List[Port] =
    env.assets
      .get(name)
      .map(_.inputs)
      .orElse(env.builtinDefs.get(name).map(_.inputs))
      .orElse(env.generatedDefs.get(name).map(_.inputs))
      .orElse(env.allFlows.get(name).map(_.inputs))
      .getOrElse(internal(s"unknown callable '$name'"))

  private def fieldType(struct: FormosaType, field: String, env: Env): FormosaType =
    val definition = struct match
      case FormosaType.Named(name) => env.structMap.get(name)
      case _                       => None
    definition
      .flatMap(_.fields.find(_.name == field).map(_.tpe))
      .getOrElse(internal(s"'${struct.render}' has no field '$field'"))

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

  private def typeOf(atom: OrderedAtom, env: Env): FormosaType = atom match
    case OrderedAtom.Var(name)      => env.types.getOrElse(name, internal(s"unknown variable '$name'"))
    case OrderedAtom.Literal(value) => literalType(value)
    case OrderedAtom.Equal(_, _)    => FormosaType.Bool
    case OrderedAtom.Binary(op, left, right) =>
      if op.arithmetic then operandType(left, right, env) else FormosaType.Bool
    case OrderedAtom.Negate(arg)       => typeOf(arg, env)
    case OrderedAtom.Text(_)           => FormosaType.String
    case OrderedAtom.Struct(_, tpe)    => tpe
    case OrderedAtom.Array(_, tpe)     => tpe
    case OrderedAtom.Part(target, _, _) => typeOf(target, env)
    case OrderedAtom.Sorted(target, _)  => typeOf(target, env)
    case OrderedAtom.Field(target, name) =>
      typeOf(target, env) match
        case _: (FormosaType.ListOf | FormosaType.Array) => FormosaType.Int32
        case struct                                      => fieldType(struct, name, env)
    case OrderedAtom.Index(target, _, _) => elementType(typeOf(target, env))

  private def elementType(tpe: FormosaType): FormosaType = tpe match
    case FormosaType.Array(element, _) => element
    case FormosaType.ListOf(element)   => element
    case other                         => internal(s"'${other.render}' has no items")

  /** Shared operand type. Tests and cases keep literals as written, so a literal takes the other side's type.
    */
  private def operandType(left: OrderedAtom, right: OrderedAtom, env: Env): FormosaType =
    val (leftType, rightType) = (typeOf(left, env), typeOf(right, env))
    left match
      case OrderedAtom.Literal(value) if FlowOperator.widen(value, rightType).isDefined => rightType
      case _                                                                            => leftType

  private def renderBinary(op: FlowOperator, left: OrderedAtom, right: OrderedAtom, env: Env): String =
    val tpe = operandType(left, right, env)
    val goType = mapType(tpe)
    val l = renderAtom(left, Some(tpe), env)
    val r = renderAtom(right, Some(tpe), env)
    val nonzero = right match
      case OrderedAtom.Literal(FlowLiteral.Int32(n)) => n != 0
      case OrderedAtom.Literal(FlowLiteral.Int64(n)) => n != 0
      case _                                         => false
    op match
      case FlowOperator.Eq => GoEquality.render(l, r, tpe, env.structMap)
      case FlowOperator.Ne if FormosaType.containsList(tpe, env.structMap) =>
        s"!${GoEquality.render(l, r, tpe, env.structMap)}"
      case _ if !op.equality && tpe.isInstanceOf[FormosaType.ListOf] =>
        if env.indexOwner.isDefined then s"__formosa_join($l, $r...)" else s"append(append($goType{}, $l...), $r...)"
      case FlowOperator.Div | FlowOperator.Mod if !nonzero =>
        s"func(a, b $goType) $goType { if b == 0 { return 0 }; return a ${op.token} b }($l, $r)"
      case _ if op.arithmetic && (tpe == FormosaType.Float32 || tpe == FormosaType.Float64) =>
        // The conversion rounds each step, so Go cannot fuse operations on some processors.
        s"$goType($l ${op.token} $r)"
      case _ => s"($l ${op.token} $r)"

  private def renderText(arg: OrderedAtom, env: Env): String = textOf(renderAtom(arg, None, env), typeOf(arg, env))

  private def renderAtom(atom: OrderedAtom, expectedType: Option[FormosaType], env: Env): String =
    val actualType = typeOf(atom, env)
    val rendered = atom match
      case OrderedAtom.Var(name) =>
        env.names.getOrElse(name, internal(s"unknown variable '$name'"))
      case OrderedAtom.Literal(value) =>
        literalToGo(value)
      case OrderedAtom.Equal(left, right) =>
        val shared = Some(operandType(left, right, env))
        s"(${renderAtom(left, shared, env)} == ${renderAtom(right, shared, env)})"
      case OrderedAtom.Binary(op, left, right) => renderBinary(op, left, right, env)
      case OrderedAtom.Negate(arg)             => s"(-${renderAtom(arg, None, env)})"
      case OrderedAtom.Text(arg)               => renderText(arg, env)
      case OrderedAtom.Struct(fields, tpe) =>
        val fieldValues = fields.toMap
        val structName = tpe match
          case FormosaType.Named(name) => name
          case other                   => internal(s"'${other.render}' is not a struct")
        val initializers = env
          .structMap(structName)
          .fields
          .map { field =>
            val rendered = renderAtom(
              fieldValues.getOrElse(field.name, internal(s"missing field '${field.name}'")),
              Some(field.tpe),
              env
            )
            s"${fieldName(field.name)}: $rendered"
          }
          .mkString(", ")
        s"${sanitizeTypeName(structName)}{$initializers}"
      case OrderedAtom.Field(target, name) =>
        val targetType = typeOf(target, env)
        val value = renderAtom(target, Some(targetType), env)
        targetType match
          case _: (FormosaType.ListOf | FormosaType.Array) => s"int32(len($value))"
          case _                                           => s"$value.${fieldName(name)}"
      case OrderedAtom.Array(items, _) =>
        val element = Some(elementType(actualType))
        s"${mapType(actualType)}{${items.map(renderAtom(_, element, env)).mkString(", ")}}"
      case OrderedAtom.Part(target, count, keep) =>
        val list = mapType(actualType)
        val part = if keep then "v[:n]" else "v[n:]"
        val limited = s"func(v $list, n int32) $list { n = max(0, min(n, int32(len(v)))); return $part }"
        s"$limited(${renderAtom(target, Some(actualType), env)}, ${renderAtom(count, Some(FormosaType.Int32), env)})"
      case OrderedAtom.Sorted(target, keys) =>
        s"__formosa_sort(${renderAtom(target, None, env)}, ${renderAtom(keys, None, env)})"
      case OrderedAtom.Index(target, index, source) =>
        typeOf(target, env) match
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
            internal(s"'${other.render}' has no items")
    maybeCast(rendered, actualType, expectedType)

  private def renderArguments(callee: String, args: List[OrderedAtom], env: Env): String =
    callableInputPorts(callee, env)
      .zip(args)
      .map((port, arg) => renderAtom(arg, Some(port.tpe), env))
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
    val resultLines = emitDiscard(region.result, FormosaType.Unit, regionEnv)
    stmtLines ++ resultLines

  private def emitLoopControl(value: OrderedValue, env: Env): List[String] =
    env.loop match
      case None => internal("loop control outside a loop")
      case Some(loopCtx) =>
        value match
          case OrderedValue.Yield(inner) =>
            val exitLines =
              if loopCtx.resultType == FormosaType.Unit then emitDiscard(inner, FormosaType.Unit, env.copy(loop = None))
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
            internal(s"a loop body ends in '$other'")

  private def emitControlBranchBody(region: OrderedRegion, env: Env): List[String] =
    val (stmtLines, regionEnv) = emitStatements(region.statements, env)
    val resultLines = emitLoopControl(region.result, regionEnv)
    stmtLines ++ resultLines

  private def emitDiscard(value: OrderedValue, tpe: FormosaType, env: Env): List[String] = value match
    case OrderedValue.Atom(atom) =>
      if tpe == FormosaType.Unit then Nil else List(s"_ = ${renderAtom(atom, Some(tpe), env)}")
    case OrderedValue.Call(_, callee, args) =>
      val retType = callableOutputType(callee, env)
      val goName = env.callableName(callee)
      val argExprs = renderArguments(callee, args, env)
      if retType == FormosaType.Unit then List(s"$goName($argExprs)")
      else List(s"_ = $goName($argExprs)")
    case OrderedValue.Condition(_, _, _, _) | OrderedValue.Loop(_, _) =>
      if tpe == FormosaType.Unit then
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
        emitValueInto(value, tmpName, tpe, nextEnv, declare = true)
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
        val bindingType = binding.tpe
        val (goName, namedEnv) = freshName(binding.name, currentEnv)
        val nextEnv = namedEnv.copy(
          names = namedEnv.names + (binding.name -> goName),
          types = namedEnv.types + (binding.name -> bindingType)
        )
        val declLine = s"var $goName ${mapType(bindingType)} = ${renderAtom(binding.initialValue, Some(bindingType), currentEnv)}"
        (lines :+ declLine, nextEnv)
    }
