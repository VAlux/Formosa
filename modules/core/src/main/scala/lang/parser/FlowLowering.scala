package lang.parser

import lang.model.FormosaType
import lang.model.flow.Flow.{CallId, FlowBinding, FlowRegion, LoopBinding, LoopBody, MatchArm}
import lang.model.flow.{Flow, FlowBlock, FlowExpr, FlowLiteral, FlowStmt, NodeInfo}

/** Converts a [[RawFlow]] (raw, sugared, source-order surface AST) into the typed [[Flow]] AST.
  *
  * Two transformations happen here:
  *   - Call sites receive a stable [[CallId]] derived from the flow name and the source-order index of the call.
  *   - Sugared surface statements (`var`, `:=`, `while`, `for`) and `if` are lowered into statements that name the variables they update.
  *
  * Lowering is per-flow; nothing depends on other flows or on the program builder.
  */
private[parser] object FlowLowering:

  def toFlowSource(raw: RawFlow): Flow =
    val lowering = new Lowering(raw)
    Flow(raw.name, raw.inputs, raw.output, lowering.statements, raw.tests, raw.declaredEffects, params = raw.params)

  /** Lowers one part of a test body. The parts share a scope, so later assertions see updates made by `:=`.
    *
    * @param mutableVars variables that earlier parts declared with `var`
    * @return the statements and every variable declared with `var` so far
    */
  def toTestStatements(raw: RawFlow, mutableVars: List[String]): (List[FlowStmt], List[String]) =
    Lowering(raw, inTest = true).lowerTestBody(mutableVars)

  /** Encapsulates the per-flow lowering state (the running call-site index).
    *
    * @param inTest leaves the `source` fields of nodes empty, retaining the diagnostic location separately.
    *               Positions in tests are only in [[NodeInfo]].
    */
  private final class Lowering(raw: RawFlow, inTest: Boolean = false):
    private var nextCallIdx = 0
    private var loopVars = Set.empty[String]
    private var inlineLines = Option.empty[SourceLines]

    private def sourceOf(at: SourceOffset): Option[lang.SourceRef] =
      field(inlineLines.flatMap(_.at(at)))
    private def field(source: Option[lang.SourceRef]): Option[lang.SourceRef] = source.filterNot(_ => inTest)

    def statements: List[FlowStmt] =
      if raw.surfaceStatements.exists(isSugared) then lowerSugaredBody()
      else raw.surfaceStatements.collect { case bind: RawFlowSurfaceStmt.Bind => lowerCoreBind(bind) }

    def lowerTestBody(mutableVars: List[String]): (List[FlowStmt], List[String]) =
      val declared = raw.surfaceStatements.collect {
        case RawFlowSurfaceStmt.Bind(name, _, true, _, _) => name
      }
      (lowerSurface(raw.surfaceStatements, mutableVars), mutableVars ++ declared)

    // ───── core lowering (no sugar) ──────────────────────────────────────────

    private def lowerRegion(region: RawFlowRegion): FlowRegion =
      FlowRegion(region.statements.map(lowerRegionStmt), lowerExpr(region.result))

    private def bound(name: String, value: RawFlowExpr): FlowBinding = value match
      case RawFlowExpr.Ascribed(expr, tpe) => FlowBinding(name, lowerExpr(expr), Some(tpe))
      case expr                            => FlowBinding(name, lowerExpr(expr))

    private def lowerRegionStmt(stmt: RawFlowStmt): FlowStmt =
      given NodeInfo = stmt.info
      stmt match
        case RawFlowStmt.Let(name, expr) => FlowStmt.Let(bound(name, expr))
        case RawFlowStmt.Discard(expr)   => FlowStmt.Discard(lowerExpr(expr))
        case RawFlowStmt.If(cond, yes, no) =>
          def block(statements: List[RawFlowStmt]) = FlowBlock(statements.map(lowerRegionStmt), Nil)
          FlowStmt.Branch(Nil, lowerExpr(cond), block(yes), block(no))
        case RawFlowStmt.For(name, over, body, source) =>
          FlowStmt.For(name, over.map(lowerExpr), Nil, FlowBlock(body.map(lowerRegionStmt), Nil), field(source))

    private def lowerExpr(expr: RawFlowExpr): FlowExpr =
      given NodeInfo = expr.info
      expr match
        case RawFlowExpr.Var(name)      => FlowExpr.Var(name)
        case RawFlowExpr.Literal(value) => FlowExpr.Literal(value)
        case RawFlowExpr.Do(region)     => FlowExpr.Do(lowerRegion(region))
        case RawFlowExpr.Ascribed(_, _) => sys.error("Only a binding can have a type")
        case RawFlowExpr.Yield(value)   => FlowExpr.Yield(lowerExpr(value))
        case RawFlowExpr.Recur(args)    => FlowExpr.Recur(args.map(lowerExpr))
        case RawFlowExpr.Loop(bindings, body) =>
          val loweredBody = lowerRegion(body)
          FlowExpr.Loop(
            bindings.map {
              case (name, RawFlowExpr.Ascribed(value, tpe)) => LoopBinding(name, lowerExpr(value), Some(tpe))
              case (name, value)                            => LoopBinding(name, lowerExpr(value))
            },
            LoopBody(loweredBody.statements, loweredBody.result)
          )
        case RawFlowExpr.IfThenElse(cond, t, e) => FlowExpr.IfThenElse(lowerExpr(cond), lowerExpr(t), lowerExpr(e))
        case RawFlowExpr.Match(scrutinee, cases, defaultBranch) =>
          FlowExpr.Match(
            lowerExpr(scrutinee),
            cases.map(arm => MatchArm(arm.pattern, lowerExpr(arm.body))(using arm.info)),
            defaultBranch.map(lowerExpr),
            requireUnitResult = false
          )
        case RawFlowExpr.StructLiteral(fields) =>
          FlowExpr.StructLiteral(fields.map((name, value) => name -> lowerExpr(value)))
        case RawFlowExpr.StructUpdate(base, fields, at) =>
          FlowExpr.StructUpdate(
            lowerExpr(base),
            fields.map((name, value) => name -> lowerExpr(value)),
            sourceOf(at)
          )
        case RawFlowExpr.ArrayLiteral(items, element, at) =>
          FlowExpr.ArrayLiteral(items.map(lowerExpr), element, sourceOf(at))
        case RawFlowExpr.Method(target, name, args, at) =>
          FlowExpr.Method(lowerExpr(target), name, args.map(lowerExpr), sourceOf(at))
        case RawFlowExpr.Lambda(params, body) => FlowExpr.Lambda(params, lowerExpr(body))
        case RawFlowExpr.Field(target, name)  => FlowExpr.Field(lowerExpr(target), name)
        case RawFlowExpr.Index(target, index, at) => FlowExpr.Index(lowerExpr(target), lowerExpr(index), sourceOf(at))
        case RawFlowExpr.Binary(op, left, right, at) =>
          FlowExpr.Binary(op, lowerExpr(left), lowerExpr(right), sourceOf(at))
        case RawFlowExpr.Negate(arg, at) => FlowExpr.Negate(lowerExpr(arg), sourceOf(at))
        case RawFlowExpr.Format(parts, at) => FlowExpr.Format(parts.map(lowerExpr), sourceOf(at))
        case RawFlowExpr.Located(inner, lines) =>
          inlineLines = Some(lines)
          val lowered = lowerExpr(inner)
          inlineLines = None
          lowered
        case RawFlowExpr.Call(callee, args) =>
          nextCallIdx += 1
          FlowExpr.Call(CallId(s"${raw.name}#$nextCallIdx:$callee"), callee, args.map(lowerExpr))

    /** Lowers a top-level statement-position expression. A bare `match` without a default is treated as a
      * statement requiring a Unit result so that callers can use it for its effects.
      */
    private def lowerExprAsStatement(expr: RawFlowExpr): FlowExpr =
      given NodeInfo = expr.info
      expr match
        case RawFlowExpr.Match(scrutinee, cases, None) if !cases.exists(_.pattern.isInstanceOf[FlowLiteral.Pattern]) =>
          FlowExpr.Match(
            lowerExpr(scrutinee),
            cases.map(arm => MatchArm(arm.pattern, lowerExpr(arm.body))(using arm.info)),
            Some(FlowExpr.Literal(FlowLiteral.Unit)),
            requireUnitResult = true
          )
        case RawFlowExpr.Match(scrutinee, cases, defaultBranch) =>
          FlowExpr.Match(
            lowerExpr(scrutinee),
            cases.map(arm => MatchArm(arm.pattern, lowerExpr(arm.body))(using arm.info)),
            defaultBranch.map(lowerExpr),
            requireUnitResult = true
          )
        case other => lowerExpr(other)

    private def lowerCoreBind(stmt: RawFlowSurfaceStmt.Bind): FlowStmt =
      given NodeInfo = stmt.info
      if stmt.result == "_" then FlowStmt.Discard(lowerExprAsStatement(stmt.expr))
      else FlowStmt.Let(bound(stmt.result, stmt.expr))

    // ───── sugar lowering ────────────────────────────────────────────────────

    /** Whether `stmt` cannot be lowered with [[lowerCoreBind]] alone — i.e. uses `var`, `:=`,
      * `while`, `for` or a statement `if`. */
    private def isSugared(stmt: RawFlowSurfaceStmt): Boolean = stmt match
      case RawFlowSurfaceStmt.Bind(_, _, isMutableDecl, isReassign, _) => isMutableDecl || isReassign
      case _: RawFlowSurfaceStmt.While | _: RawFlowSurfaceStmt.For | _: RawFlowSurfaceStmt.If => true

    /** Lowers a flow body that contains sugared constructs into a single [[FlowExpr.Do]] region. */
    private def lowerSugaredBody(): List[FlowStmt] =
      val unit = raw.output.tpe == FormosaType.Unit
      val result = if unit then FlowExpr.Literal(FlowLiteral.Unit) else FlowExpr.Var(raw.output.name)
      val region = FlowExpr.Do(FlowRegion(lowerSurface(raw.surfaceStatements, Nil), result))
      List(if unit then FlowStmt.Discard(region) else FlowStmt.Let(FlowBinding(raw.output.name, region)))

    /** `mutableVars` holds the visible names declared with `var`, so that nested updates can be validated. */
    private def lowerSurface(statements: List[RawFlowSurfaceStmt], mutableVars: List[String]): List[FlowStmt] =
      var visible = mutableVars

      /** Variables from outside `blocks` that they update, in declaration order. */
      def updated(blocks: List[RawFlowSurfaceStmt]*): List[String] =
        val names = blocks.flatMap(_.flatMap(assigned)).toSet
        visible.filter(names)

      def block(body: List[RawFlowSurfaceStmt], names: List[String]): FlowBlock =
        rejectLostOutput(body)
        FlowBlock(lowerSurface(body, visible), names.map(FlowExpr.Var(_)))

      statements.map { stmt =>
        given NodeInfo = stmt.info
        stmt match
          case RawFlowSurfaceStmt.Bind(result, expr, isMutableDecl, isReassign, source) =>
            if isReassign && loopVars(result) && !visible.contains(result) then
              throw FlowTypeError(s"'$result' is a loop variable and can't be updated", source)
            enforceMutationRules(result, isMutableDecl, isReassign, visible)
            val lowered =
              if result == "_" then FlowStmt.Discard(lowerExprAsStatement(expr))
              else if isReassign then FlowStmt.Assign(result, lowerExpr(expr), field(source))
              else FlowStmt.Let(bound(result, expr))
            if isMutableDecl then visible = visible :+ result
            lowered
          case RawFlowSurfaceStmt.While(cond, body) =>
            val names = updated(body)
            FlowStmt.Repeat(names, lowerExpr(cond), block(body, names))
          case RawFlowSurfaceStmt.For(name, over, body, source) =>
            if visible.contains(name) then
              throw FlowTypeError(
                s"'$name' is already declared with 'var'. Use another name for the loop variable",
                source
              )
            loopVars += name
            val names = updated(body)
            FlowStmt.For(name, over.map(lowerExpr), names, block(body, names), field(source))
          case RawFlowSurfaceStmt.If(cond, yes, no) =>
            val names = updated(yes, no)
            FlowStmt.Branch(names, lowerExpr(cond), block(yes, names), block(no, names))
      }

    private def assigned(stmt: RawFlowSurfaceStmt): List[String] = stmt match
      case bind: RawFlowSurfaceStmt.Bind         => if bind.isReassign then List(bind.result) else Nil
      case RawFlowSurfaceStmt.While(_, body)     => body.flatMap(assigned)
      case loop: RawFlowSurfaceStmt.For          => loop.body.flatMap(assigned)
      case RawFlowSurfaceStmt.If(_, yes, no)     => (yes ++ no).flatMap(assigned)

    /** A plain binding ends with its block, so the output would silently miss the value. */
    private def rejectLostOutput(body: List[RawFlowSurfaceStmt]): Unit =
      body.foreach {
        case RawFlowSurfaceStmt.Bind(name, _, false, false, source)
            if name != "_" && name == raw.output.name =>
          throw FlowTypeError(
            s"Declare '$name' with 'var' before this block and update it with ':='. A binding ends with its block",
            source
          )
        case _ => ()
      }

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
