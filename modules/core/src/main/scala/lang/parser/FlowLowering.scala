package lang.parser

import lang.model.FormosaType
import lang.model.flow.Flow.{CallId, FlowBinding, FlowRegion, LoopBinding, LoopBody, MatchArm}
import lang.model.flow.{Flow, FlowExpr, FlowLiteral, FlowStmt}

/** Converts a [[RawFlow]] (raw, sugared, source-order surface AST) into the typed [[Flow]] AST.
  *
  * Two transformations happen here:
  *   - Call sites receive a stable [[CallId]] derived from the flow name and the source-order index of the call.
  *   - Sugared surface statements (`var`, `:=`, `while`) are lowered into core regions backed by `loop`/`recur`.
  *
  * Lowering is per-flow; nothing depends on other flows or on the program builder.
  */
private[parser] object FlowLowering:

  def toFlowSource(raw: RawFlow): Flow =
    val lowering = new Lowering(raw)
    Flow(raw.name, raw.inputs, raw.output, lowering.statements, raw.tests, raw.declaredEffects)

  /** Encapsulates the per-flow lowering state (the running call-site index). */
  private final class Lowering(raw: RawFlow):
    private var nextCallIdx = 0
    private var inlineSource = Option.empty[lang.SourceRef]

    val statements: List[FlowStmt] =
      if raw.surfaceStatements.exists(isSugared) then lowerSugaredBody()
      else raw.surfaceStatements.collect { case bind: RawFlowSurfaceStmt.Bind => lowerCoreBind(bind) }

    // ───── core lowering (no sugar) ──────────────────────────────────────────

    private def lowerRegion(region: RawFlowRegion): FlowRegion =
      val statements = region.statements.map {
        case RawFlowStmt.Let(name, expr) => FlowStmt.Let(FlowBinding(name, lowerExpr(expr)))
        case RawFlowStmt.Discard(expr)   => FlowStmt.Discard(lowerExpr(expr))
      }
      FlowRegion(statements, lowerExpr(region.result))

    private def lowerExpr(expr: RawFlowExpr): FlowExpr = expr match
      case RawFlowExpr.Var(name)      => FlowExpr.Var(name)
      case RawFlowExpr.Literal(value) => FlowExpr.Literal(value)
      case RawFlowExpr.Do(region)     => FlowExpr.Do(lowerRegion(region))
      case RawFlowExpr.Yield(value)   => FlowExpr.Yield(lowerExpr(value))
      case RawFlowExpr.Recur(args)    => FlowExpr.Recur(args.map(lowerExpr))
      case RawFlowExpr.Loop(bindings, body) =>
        val loweredBody = lowerRegion(body)
        FlowExpr.Loop(
          bindings.map((name, value) => LoopBinding(name, lowerExpr(value))),
          LoopBody(loweredBody.statements, loweredBody.result)
        )
      case RawFlowExpr.IfThenElse(cond, t, e) => FlowExpr.IfThenElse(lowerExpr(cond), lowerExpr(t), lowerExpr(e))
      case RawFlowExpr.Match(scrutinee, cases, defaultBranch) =>
        FlowExpr.Match(
          lowerExpr(scrutinee),
          cases.map(arm => MatchArm(arm.pattern, lowerExpr(arm.body))),
          defaultBranch.map(lowerExpr),
          requireUnitResult = false
        )
      case RawFlowExpr.StructLiteral(fields) =>
        FlowExpr.StructLiteral(fields.map((name, value) => name -> lowerExpr(value)))
      case RawFlowExpr.StructUpdate(base, fields) =>
        FlowExpr.StructUpdate(
          lowerExpr(base),
          fields.map((name, value) => name -> lowerExpr(value)),
          inlineSource
        )
      case RawFlowExpr.ArrayLiteral(items)  => FlowExpr.ArrayLiteral(items.map(lowerExpr))
      case RawFlowExpr.Field(target, name)  => FlowExpr.Field(lowerExpr(target), name)
      case RawFlowExpr.Index(target, index) => FlowExpr.Index(lowerExpr(target), lowerExpr(index))
      case RawFlowExpr.Binary(op, left, right) =>
        FlowExpr.Binary(op, lowerExpr(left), lowerExpr(right), inlineSource)
      case RawFlowExpr.Negate(arg) => FlowExpr.Negate(lowerExpr(arg), inlineSource)
      case RawFlowExpr.Located(inner, source) =>
        inlineSource = Some(source)
        val lowered = lowerExpr(inner)
        inlineSource = None
        lowered
      case RawFlowExpr.Call(callee, args) =>
        nextCallIdx += 1
        FlowExpr.Call(CallId(s"${raw.name}#$nextCallIdx:$callee"), callee, args.map(lowerExpr))

    /** Lowers a top-level statement-position expression. A bare `match` without a default is treated as a
      * statement requiring a Unit result so that callers can use it for its effects.
      */
    private def lowerExprAsStatement(expr: RawFlowExpr): FlowExpr = expr match
      case RawFlowExpr.Match(scrutinee, cases, None) if !cases.exists(_.pattern.isInstanceOf[FlowLiteral.Pattern]) =>
        FlowExpr.Match(
          lowerExpr(scrutinee),
          cases.map(arm => MatchArm(arm.pattern, lowerExpr(arm.body))),
          Some(FlowExpr.Literal(FlowLiteral.Unit)),
          requireUnitResult = true
        )
      case RawFlowExpr.Match(scrutinee, cases, defaultBranch) =>
        FlowExpr.Match(
          lowerExpr(scrutinee),
          cases.map(arm => MatchArm(arm.pattern, lowerExpr(arm.body))),
          defaultBranch.map(lowerExpr),
          requireUnitResult = true
        )
      case other => lowerExpr(other)

    private def lowerCoreBind(stmt: RawFlowSurfaceStmt.Bind): FlowStmt =
      if stmt.result == "_" then FlowStmt.Discard(lowerExprAsStatement(stmt.expr))
      else FlowStmt.Let(FlowBinding(stmt.result, lowerExpr(stmt.expr)))

    // ───── sugar lowering ────────────────────────────────────────────────────

    /** Whether `stmt` cannot be lowered with [[lowerCoreBind]] alone — i.e. uses `var`, `:=`, or `while`. */
    private def isSugared(stmt: RawFlowSurfaceStmt): Boolean = stmt match
      case RawFlowSurfaceStmt.Bind(_, _, isMutableDecl, isReassign) => isMutableDecl || isReassign
      case RawFlowSurfaceStmt.While(_, _)                           => true

    /** Lowers a flow body that contains sugared constructs into a single [[FlowExpr.Do]] region whose body emulates
      * the imperative effects with `loop`/`recur` and a final yield carrying the output port.
      */
    private def lowerSugaredBody(): List[FlowStmt] =
      val exitExpr =
        if raw.output.tpe == FormosaType.Unit then FlowExpr.Literal(FlowLiteral.Unit)
        else FlowExpr.Var(raw.output.name)
      val region = lowerSurfaceBlock(raw.surfaceStatements, Nil, exitExpr)
      if raw.output.tpe == FormosaType.Unit then List(FlowStmt.Discard(FlowExpr.Do(region)))
      else List(FlowStmt.Let(FlowBinding(raw.output.name, FlowExpr.Do(region))))

    /** Recursively lowers a chunk of surface statements into a [[FlowRegion]]. The `mutableVars` accumulator tracks
      * the names declared with `var` so that nested `:=` reassignments can be validated and `while` loops can carry
      * the right loop-bindings.
      */
    private def lowerSurfaceBlock(
        statements: List[RawFlowSurfaceStmt],
        mutableVars: List[String],
        exitExpr: => FlowExpr
    ): FlowRegion = statements match
      case Nil => FlowRegion(Nil, exitExpr)

      case RawFlowSurfaceStmt.Bind(result, expr, isMutableDecl, isReassign) :: tail =>
        enforceMutationRules(result, isMutableDecl, isReassign, mutableVars)
        val nextMutable = if isMutableDecl then mutableVars :+ result else mutableVars
        val tailRegion = lowerSurfaceBlock(tail, nextMutable, exitExpr)
        val stmt =
          if result == "_" then FlowStmt.Discard(lowerExprAsStatement(expr))
          else FlowStmt.Let(FlowBinding(result, lowerExpr(expr)))
        tailRegion.copy(statements = stmt :: tailRegion.statements)

      case RawFlowSurfaceStmt.While(cond, body) :: tail =>
        val carried = mutableVars.distinct
        val bodyRegion = lowerSurfaceBlock(body, carried, FlowExpr.Recur(carried.map(FlowExpr.Var.apply)))
        val exitRegion = lowerSurfaceBlock(tail, carried, exitExpr)
        val loopExpr = FlowExpr.Loop(
          carried.map(name => LoopBinding(name, FlowExpr.Var(name))),
          LoopBody(
            Nil,
            FlowExpr.IfThenElse(
              lowerExpr(cond),
              FlowExpr.Do(bodyRegion),
              FlowExpr.Do(exitRegion.copy(result = FlowExpr.Yield(exitRegion.result)))
            )
          )
        )
        FlowRegion(Nil, loopExpr)

    private def enforceMutationRules(
        result: String,
        isMutableDecl: Boolean,
        isReassign: Boolean,
        mutableVars: List[String]
    ): Unit =
      if isMutableDecl && mutableVars.contains(result) then
        sys.error(s"Flow '${raw.name}' redeclares mutable variable '$result'")
      if isReassign && !mutableVars.contains(result) then
        sys.error(s"Flow '${raw.name}' reassigns '$result' without a preceding 'var' declaration")
      if !isReassign && !isMutableDecl && mutableVars.contains(result) then
        sys.error(s"Flow '${raw.name}' must use ':=' to update mutable variable '$result'")
