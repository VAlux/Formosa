package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.*
import lang.parser.ParserShared.*

import java.nio.file.Path

/** Parsed source expression used in flow assignments before typed/source AST construction. */
private[lang] sealed trait RawFlowExpr

private[lang] object RawFlowExpr:
  final case class Var(name: String) extends RawFlowExpr
  final case class Literal(value: FlowLiteral) extends RawFlowExpr
  final case class Call(callee: String, args: List[RawFlowExpr]) extends RawFlowExpr
  final case class Field(target: RawFlowExpr, name: String) extends RawFlowExpr
  final case class Match(scrutinee: RawFlowExpr, cases: List[RawMatchArm], defaultBranch: Option[RawFlowExpr])
      extends RawFlowExpr
  final case class StructLiteral(fields: List[(String, RawFlowExpr)]) extends RawFlowExpr

  /** Source array literal before contextual type inference has assigned a concrete fixed-size array type. */
  final case class ArrayLiteral(items: List[RawFlowExpr]) extends RawFlowExpr

  /** Source postfix indexing operation before it is lowered into the typed flow AST. */
  final case class Index(target: RawFlowExpr, index: RawFlowExpr) extends RawFlowExpr
  final case class Do(region: RawFlowRegion) extends RawFlowExpr
  final case class IfThenElse(cond: RawFlowExpr, thenBranch: RawFlowExpr, elseBranch: RawFlowExpr) extends RawFlowExpr
  final case class Yield(expr: RawFlowExpr) extends RawFlowExpr
  final case class Recur(args: List[RawFlowExpr]) extends RawFlowExpr
  final case class Loop(bindings: List[(String, RawFlowExpr)], body: RawFlowRegion) extends RawFlowExpr

private[lang] sealed trait RawFlowStmt

private[lang] object RawFlowStmt:
  final case class Let(result: String, expr: RawFlowExpr) extends RawFlowStmt
  final case class Discard(expr: RawFlowExpr) extends RawFlowStmt

private[lang] case class RawFlowRegion(statements: List[RawFlowStmt], result: RawFlowExpr)

private[lang] case class RawMatchArm(pattern: FlowLiteral, body: RawFlowExpr)

private[lang] sealed trait RawFlowSurfaceStmt

private[lang] object RawFlowSurfaceStmt:
  final case class Bind(result: String, expr: RawFlowExpr, isMutableDecl: Boolean = false, isReassign: Boolean = false)
      extends RawFlowSurfaceStmt
  final case class While(cond: RawFlowExpr, body: List[RawFlowSurfaceStmt]) extends RawFlowSurfaceStmt

private[lang] case class RawCallableMeta(
    declaredEffects: Option[EffectSet] = None
)

/** Parsed legacy/source-compatible flow before normalization. */
private[lang] case class RawFlow(
    name: String,
    inputs: List[Port],
    output: Port,
    surfaceStatements: List[RawFlowSurfaceStmt],
    tests: List[CallableTest] = Nil,
    declaredEffects: Option[EffectSet] = None
)

/** Unvalidated, undesugared contents of a single parsed file. */
private[lang] case class RawProgramDef(
    structs: List[StructDef],
    blocks: List[BlockDef],
    builtins: List[BuiltinDef],
    rawFlows: List[RawFlow]
)

object Parser:

  /** Parses a Formosa markdown source file into a [[ProgramDef]]. */
  def parseProgramDef(src: String): ProgramDef =
    val (_, raw) = parseRaw(src)
    buildProgramDef(raw)

  /** Parses `src` into a [[RawProgramDef]] (no desugaring or type-validation) and also returns any `@import` paths
    * declared at the top of the file.
    */
  private[lang] def parseRaw(src: String): (List[String], RawProgramDef) =
    val normalised = if src.endsWith("\n") then src else src + "\n"
    parse(normalised, p => parser(using p)) match
      case Parsed.Success(value, _) =>
        val structs = value.collect { case s: StructDef => s }.toList
        val blocks = value.collect { case b: BlockDef => b }.toList
        val builtins = value.collect { case b: BuiltinDef => b }.toList
        val rawFlows = value.collect { case rf: RawFlow => rf }.toList
        (extractImportPaths(src), RawProgramDef(structs, blocks, builtins, rawFlows))
      case failure: Parsed.Failure =>
        sys.error(failure.trace().longAggregateMsg)

  private def parser[$: P]: P[Seq[Product]] =
    P(topLevel.rep.map(_.flatten))

  private def topLevel[$: P]: P[Option[Product]] =
    P(
      (StructParser.structDecl | BuiltinParser.builtin | BlockParser.effect | BlockParser.block | FlowParser.flow)
        .map(Some(_)) |
        skipItem.map(_ => None)
    )

  /** Tolerant skip: consumes one item that is not a block or flow heading. Handles HR separators (`---`), blank lines,
    * and any other content line.
    */
  private def skipItem[$: P]: P[Unit] =
    P("---" ~ CharsWhile(_ != '\n', 0) ~ nl | nl | anyLine)

  /** Extracts `@import` paths declared at the top of the source (before any `##`/`###` definitions). Blank lines
    * between directives are tolerated; scanning stops at the first non-blank, non-import line.
    */
  def extractImportPaths(src: String): List[String] =
    src.linesIterator
      .dropWhile(_.isBlank)
      .takeWhile(l => l.isBlank || l.trim.startsWith("@import"))
      .collect { case l if l.trim.startsWith("@import") => l.trim.stripPrefix("@import").trim }
      .toList

  /** Validates and desugars a [[RawProgramDef]] into a [[ProgramDef]].
    *
    * Called once on the fully-merged raw data so that cross-file references (blocks and flows from imported files) are
    * in scope during flow desugaring.
    */
  private[lang] def buildProgramDef(raw: RawProgramDef): ProgramDef =
    val RawProgramDef(structs, blocks, builtins, rawFlows) = raw

    // Validate struct field types in declaration order (no forward refs inside structs).
    structs.foldLeft(Set.empty[String]) { (knownSoFar, s) =>
      s.fields.foreach { f =>
        if !FormosaType.isKnownType(f.tpe, knownSoFar) then
          sys.error(s"Unknown type '${f.tpe}' in struct '${s.name}.${f.name}'")
      }
      knownSoFar + s.name
    }

    val structNames = structs.map(_.name).toSet

    // Validate block port types.
    blocks.foreach { block =>
      block.inputs.foreach { port =>
        if port.tpe == FormosaType.Unit then
          sys.error(s"'unit' is not a valid input type in block '${block.name}.${port.name}'")
        if !FormosaType.isKnownType(port.tpe, structNames) then
          sys.error(s"Unknown type '${port.tpe}' in block '${block.name}'")
      }
      if !FormosaType.isKnownType(block.output.tpe, structNames) then
        sys.error(s"Unknown type '${block.output.tpe}' in block '${block.name}'")
      PromptInterpolation.validateBlock(block, structs)
    }

    builtins.foreach { builtin =>
      builtin.inputs.foreach { port =>
        if port.tpe == FormosaType.Unit then
          sys.error(s"'unit' is not a valid input type in builtin '${builtin.name}.${port.name}'")

        if !FormosaType.isKnownType(port.tpe, structNames) then
          sys.error(s"Unknown type '${port.tpe}' in builtin '${builtin.name}'")
      }

      if !FormosaType.isKnownType(builtin.output.tpe, structNames) then
        sys.error(s"Unknown type '${builtin.output.tpe}' in builtin '${builtin.name}'")

      if builtin.declaredEffects.isEmpty then sys.error(s"Builtin '${builtin.name}' must declare non-empty @effects")
    }

    val blocksWithEffects = blocks.map { block =>
      if block.isEffect && block.declaredEffects.forall(_.isEmpty) then
        sys.error(s"Effect block '${block.name}' must declare @effects")
      if !block.isEffect && block.declaredEffects.exists(_.nonEmpty) then
        sys.error(s"Pure block '${block.name}' cannot declare @effects; use '### Effect:' or a future builtin instead")
      val inferredEffects =
        if block.isEffect then block.declaredEffects.getOrElse(EffectSet.empty)
        else EffectSet.empty
      if block.declaredEffects.exists(_ != inferredEffects) then
        sys.error(
          s"Block '${block.name}' declared @effects {${block.declaredEffects.map(EffectSet.render).getOrElse("")}} do not match inferred effects {${EffectSet
              .render(inferredEffects)}}"
        )
      block.copy(inferredEffects = inferredEffects)
    }

    val blockMap = blocksWithEffects.map(b => b.name -> b).toMap
    val builtinMap = builtins.map(b => b.name -> b).toMap
    val flows = rawFlows.map(FlowParser.toFlowSource)

    def validateExpr(expr: FlowExpr, flowName: String, visibleFlows: Set[String], insideLoop: Boolean = false): Unit =
      expr match
        case FlowExpr.Var(_) | FlowExpr.Literal(_) => ()
        case FlowExpr.StructLiteral(fields) =>
          fields.foreach { case (_, value) => validateExpr(value, flowName, visibleFlows, insideLoop) }
        case FlowExpr.ArrayLiteral(items) =>
          items.foreach(validateExpr(_, flowName, visibleFlows, insideLoop))
        case FlowExpr.Field(target, _) =>
          validateExpr(target, flowName, visibleFlows, insideLoop)
        case FlowExpr.Index(target, index) =>
          validateExpr(target, flowName, visibleFlows, insideLoop)
          validateExpr(index, flowName, visibleFlows, insideLoop)
        case FlowExpr.Call(_, calleeName, args) =>
          if calleeName.equalsIgnoreCase("Main") then sys.error(s"Flow 'Main' cannot be called from flow '$flowName'")
          if !blockMap.contains(calleeName) && !builtinMap.contains(calleeName) && !visibleFlows.contains(calleeName)
          then sys.error(s"Unknown block, builtin, or flow '$calleeName' referenced in flow '$flowName'")
          args.foreach(validateExpr(_, flowName, visibleFlows, insideLoop))
        case FlowExpr.Do(region) =>
          region.statements.foreach {
            case FlowStmt.Let(FlowBinding(_, value)) => validateExpr(value, flowName, visibleFlows, insideLoop)
            case FlowStmt.Discard(value)             => validateExpr(value, flowName, visibleFlows, insideLoop)
          }
          validateExpr(region.result, flowName, visibleFlows, insideLoop)
        case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
          validateExpr(cond, flowName, visibleFlows, insideLoop)
          validateExpr(thenBranch, flowName, visibleFlows, insideLoop)
          validateExpr(elseBranch, flowName, visibleFlows, insideLoop)
        case FlowExpr.Match(scrutinee, cases, defaultBranch, _) =>
          validateExpr(scrutinee, flowName, visibleFlows, insideLoop)
          cases.foreach(arm => validateExpr(arm.body, flowName, visibleFlows, insideLoop))
          defaultBranch.foreach(validateExpr(_, flowName, visibleFlows, insideLoop))
        case FlowExpr.Yield(value) =>
          if !insideLoop then sys.error(s"'yield' may only appear inside loop bodies in flow '$flowName'")
          validateExpr(value, flowName, visibleFlows, insideLoop = true)
        case FlowExpr.Recur(args) =>
          if !insideLoop then sys.error(s"'recur' may only appear inside loop bodies in flow '$flowName'")
          args.foreach(validateExpr(_, flowName, visibleFlows, insideLoop = true))
        case FlowExpr.Loop(bindings, body) =>
          def validateLoopControl(expr: FlowExpr): Unit = expr match
            case FlowExpr.Yield(value) =>
              validateExpr(value, flowName, visibleFlows, insideLoop = true)
            case FlowExpr.Recur(args) =>
              if args.length != bindings.length then
                sys.error(
                  s"'recur' in flow '$flowName' expects ${bindings.length} argument(s) to match loop-carried bindings, got ${args.length}"
                )
              args.foreach(validateExpr(_, flowName, visibleFlows, insideLoop = true))
            case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
              validateExpr(cond, flowName, visibleFlows, insideLoop = true)
              validateLoopControl(thenBranch)
              validateLoopControl(elseBranch)
            case FlowExpr.Do(region) =>
              region.statements.foreach {
                case FlowStmt.Let(FlowBinding(_, value)) =>
                  validateExpr(value, flowName, visibleFlows, insideLoop = true)
                case FlowStmt.Discard(value) => validateExpr(value, flowName, visibleFlows, insideLoop = true)
              }
              validateLoopControl(region.result)
            case other =>
              sys.error(
                s"Loop body in flow '$flowName' must terminate with yield/recur (optionally through if/do), found '${other}'"
              )

          bindings.foreach(binding => validateExpr(binding.initialValue, flowName, visibleFlows, insideLoop = false))
          body.statements.foreach {
            case FlowStmt.Let(FlowBinding(_, value)) => validateExpr(value, flowName, visibleFlows, insideLoop = true)
            case FlowStmt.Discard(value)             => validateExpr(value, flowName, visibleFlows, insideLoop = true)
          }
          validateLoopControl(body.result)

    flows.foldLeft(Set.empty[String]) { (visible, flow) =>
      flow.statements.foreach {
        case FlowStmt.Let(FlowBinding(_, expr)) => validateExpr(expr, flow.name, visible)
        case FlowStmt.Discard(expr)             => validateExpr(expr, flow.name, visible)
      }
      visible + flow.name
    }

    def inferExprEffects(expr: FlowExpr, visibleFlowEffects: Map[String, EffectSet]): EffectSet = expr match
      case FlowExpr.Var(_) | FlowExpr.Literal(_) => EffectSet.empty
      case FlowExpr.StructLiteral(fields) =>
        fields.foldLeft(EffectSet.empty) { case (acc, (_, value)) =>
          acc ++ inferExprEffects(value, visibleFlowEffects)
        }
      case FlowExpr.ArrayLiteral(items) =>
        items.foldLeft(EffectSet.empty)((acc, item) => acc ++ inferExprEffects(item, visibleFlowEffects))
      case FlowExpr.Field(target, _) =>
        inferExprEffects(target, visibleFlowEffects)
      case FlowExpr.Index(target, index) =>
        inferExprEffects(target, visibleFlowEffects) ++ inferExprEffects(index, visibleFlowEffects)
      case FlowExpr.Call(_, calleeName, args) =>
        val calleeEffects =
          blockMap
            .get(calleeName)
            .map(_.effectiveEffects)
            .orElse(builtinMap.get(calleeName).map(_.effectiveEffects))
            .orElse(visibleFlowEffects.get(calleeName))
            .getOrElse(EffectSet.empty)
        args.foldLeft(calleeEffects)((acc, arg) => acc ++ inferExprEffects(arg, visibleFlowEffects))
      case FlowExpr.Do(region) =>
        inferRegionEffects(region, visibleFlowEffects)
      case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
        inferExprEffects(cond, visibleFlowEffects) ++
          inferExprEffects(thenBranch, visibleFlowEffects) ++
          inferExprEffects(elseBranch, visibleFlowEffects)
      case FlowExpr.Match(scrutinee, cases, defaultBranch, _) =>
        inferExprEffects(scrutinee, visibleFlowEffects) ++
          cases.foldLeft(EffectSet.empty)((acc, arm) => acc ++ inferExprEffects(arm.body, visibleFlowEffects)) ++
          defaultBranch.fold(EffectSet.empty)(inferExprEffects(_, visibleFlowEffects))
      case FlowExpr.Yield(value) =>
        inferExprEffects(value, visibleFlowEffects)
      case FlowExpr.Recur(args) =>
        args.foldLeft(EffectSet.empty)((acc, arg) => acc ++ inferExprEffects(arg, visibleFlowEffects))
      case FlowExpr.Loop(bindings, body) =>
        bindings.foldLeft(inferLoopBodyEffects(body, visibleFlowEffects)) { (acc, binding) =>
          acc ++ inferExprEffects(binding.initialValue, visibleFlowEffects)
        }

    def inferStmtEffects(stmt: FlowStmt, visibleFlowEffects: Map[String, EffectSet]): EffectSet = stmt match
      case FlowStmt.Let(FlowBinding(_, expr)) => inferExprEffects(expr, visibleFlowEffects)
      case FlowStmt.Discard(expr)             => inferExprEffects(expr, visibleFlowEffects)

    def inferRegionEffects(region: FlowRegion, visibleFlowEffects: Map[String, EffectSet]): EffectSet =
      region.statements.foldLeft(inferExprEffects(region.result, visibleFlowEffects)) { (acc, stmt) =>
        acc ++ inferStmtEffects(stmt, visibleFlowEffects)
      }

    def inferLoopBodyEffects(body: LoopBody, visibleFlowEffects: Map[String, EffectSet]): EffectSet =
      body.statements.foldLeft(inferExprEffects(body.result, visibleFlowEffects)) { (acc, stmt) =>
        acc ++ inferStmtEffects(stmt, visibleFlowEffects)
      }

    val flowsWithEffects = flows
      .foldLeft((List.empty[Flow], Map.empty[String, EffectSet])) { case ((acc, visible), flow) =>
        val inferredEffects = flow.statements.foldLeft(EffectSet.empty) { (effects, stmt) =>
          effects ++ inferStmtEffects(stmt, visible)
        }
        flow.declaredEffects.foreach { declared =>
          if inferredEffects != declared then
            sys.error(
              s"Flow '${flow.name}' declared @effects {${EffectSet
                  .render(declared)}} do not match inferred effects {${EffectSet.render(inferredEffects)}}"
            )
        }
        val enrichedFlow = flow.copy(inferredEffects = inferredEffects)
        (acc :+ enrichedFlow, visible + (flow.name -> enrichedFlow.effectiveEffects))
      }
      ._1

    def collectExprCallees(expr: FlowExpr): Set[String] = expr match
      case FlowExpr.Var(_) | FlowExpr.Literal(_) => Set.empty
      case FlowExpr.StructLiteral(fields) =>
        fields.flatMap { case (_, value) => collectExprCallees(value) }.toSet
      case FlowExpr.ArrayLiteral(items) =>
        items.flatMap(collectExprCallees).toSet
      case FlowExpr.Field(target, _) =>
        collectExprCallees(target)
      case FlowExpr.Index(target, index) =>
        collectExprCallees(target) ++ collectExprCallees(index)
      case FlowExpr.Call(_, calleeName, args) =>
        Set(calleeName) ++ args.flatMap(collectExprCallees)
      case FlowExpr.Do(region) =>
        region.statements.flatMap(collectStmtCallees).toSet ++ collectExprCallees(region.result)
      case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
        collectExprCallees(cond) ++ collectExprCallees(thenBranch) ++ collectExprCallees(elseBranch)
      case FlowExpr.Match(scrutinee, cases, defaultBranch, _) =>
        collectExprCallees(scrutinee) ++
          cases.flatMap(arm => collectExprCallees(arm.body)).toSet ++
          defaultBranch.toSet.flatMap(collectExprCallees)
      case FlowExpr.Yield(value) =>
        collectExprCallees(value)
      case FlowExpr.Recur(args) =>
        args.flatMap(collectExprCallees).toSet
      case FlowExpr.Loop(bindings, body) =>
        bindings.flatMap(binding => collectExprCallees(binding.initialValue)).toSet ++
          body.statements.flatMap(collectStmtCallees).toSet ++
          collectExprCallees(body.result)

    def collectStmtCallees(stmt: FlowStmt): Set[String] = stmt match
      case FlowStmt.Let(FlowBinding(_, expr)) => collectExprCallees(expr)
      case FlowStmt.Discard(expr)             => collectExprCallees(expr)

    def collectTestCallees(test: CallableTest): Set[String] =
      test.statements.flatMap {
        case TestStmt.Flow(stmt) => collectStmtCallees(stmt)
        case TestStmt.Expect(TestAssertion.Bool(expr), _) =>
          collectExprCallees(expr)
        case TestStmt.Expect(TestAssertion.Compare(lhs, _, rhs), _) =>
          collectExprCallees(lhs) ++ collectExprCallees(rhs)
      }.toSet

    blocksWithEffects.foreach { block =>
      if block.tests.nonEmpty && block.effectiveEffects.nonEmpty then
        sys.error(s"Block '${block.name}' is effectful and cannot define #### Tests in V1")
      block.tests.foreach { test =>
        val callees = collectTestCallees(test)
        val invalid = callees.filter(_ != block.name)
        if invalid.nonEmpty then
          sys.error(
            s"Block test '${test.name}' may only call the enclosing block '${block.name}', found: ${invalid.toList.sorted
                .mkString(", ")}"
          )
      }
    }

    flowsWithEffects.foreach { flow =>
      if flow.tests.nonEmpty && flow.effectiveEffects.nonEmpty then
        sys.error(s"Flow '${flow.name}' is effectful and cannot define #### Tests in V1")
    }

    val orderedFlows = flowsWithEffects.map(FlowNormalizer.normalize)

    // Build flowDefs incrementally so each flow can only reference previously defined flows.
    val normalizedFlows = orderedFlows
      .foldLeft((List.empty[NormalizedFlow], Map.empty[String, OrderedFlow])) { case ((acc, seen), orderedFlow) =>
        val lowered = scala.util.Try(FlowNormalizer.lower(orderedFlow, blockMap, seen)).toOption
        val nextSeen = lowered.fold(seen)(_ => seen + (orderedFlow.name -> orderedFlow))
        (lowered.fold(acc)(acc :+ _), nextSeen)
      }
      ._1

    // Validate flow port types.
    flowsWithEffects.foreach { f =>
      f.inputs.foreach { p =>
        if p.tpe == FormosaType.Unit then sys.error(s"'unit' is not a valid input type in flow '${f.name}.${p.name}'")
        if !FormosaType.isKnownType(p.tpe, structNames) then sys.error(s"Unknown type '${p.tpe}' in flow '${f.name}'")
      }
      List(f.output).foreach { p =>
        if !FormosaType.isKnownType(p.tpe, structNames) then sys.error(s"Unknown type '${p.tpe}' in flow '${f.name}'")
      }
    }

    ProgramDef(structs, blocksWithEffects, builtins, flowsWithEffects, orderedFlows, normalizedFlows)

  def parseProgramDef(file: Path): ProgramDef =
    ImportResolver.load(file.toAbsolutePath.normalize())
