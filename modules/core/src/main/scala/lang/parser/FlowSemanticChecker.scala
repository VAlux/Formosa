package lang.parser

import lang.{Diagnostic, DiagnosticDomain, SourceRef}
import lang.model.flow.Flow.{FlowBinding, FlowRegion}
import lang.model.flow.{Flow, FlowExpr, FlowStmt}

/** Reports unknown callees, illegal recursive references and misuse of loop-control expressions (`yield`/`recur`)
  * for every flow in a program.
  *
  * Knows which callees are defined (`callableSymbols`) and which flows are visible at a given check point so that
  * later flows can call earlier ones but not vice-versa.
  */
private[parser] final class FlowSemanticChecker(
    callableSymbols: Set[String],
    flowSource: String => Option[SourceRef]
):

  /** Validate every statement of `flow` assuming the flows listed in `visibleFlows` are already defined. */
  def check(flow: Flow, visibleFlows: Set[String]): Vector[Diagnostic] =
    val recursive = flow.contract.decreases.isDefined && flow.contract.invariants.isEmpty
    val visible = if recursive then visibleFlows + flow.name else visibleFlows
    flow.statements.toVector.flatMap {
      case FlowStmt.Let(FlowBinding(_, expr)) => validateExpr(expr, flow.name, visible)
      case FlowStmt.Discard(expr)             => validateExpr(expr, flow.name, visible)
    }

  private def diag(flowName: String, message: String): Diagnostic =
    Diagnostic(DiagnosticDomain.parsing, message, flowSource(flowName))

  private def validateExpr(
      expr: FlowExpr,
      flowName: String,
      visibleFlows: Set[String],
      insideLoop: Boolean = false
  ): Vector[Diagnostic] = expr match
    case FlowExpr.Var(_) | FlowExpr.Literal(_) => Vector.empty
    case FlowExpr.StructLiteral(fields) =>
      fields.toVector.flatMap((_, value) => validateExpr(value, flowName, visibleFlows, insideLoop))
    case FlowExpr.StructUpdate(base, fields, _, _) =>
      validateExpr(base, flowName, visibleFlows, insideLoop) ++
        fields.toVector.flatMap((_, value) => validateExpr(value, flowName, visibleFlows, insideLoop))
    case FlowExpr.ArrayLiteral(items) =>
      items.toVector.flatMap(validateExpr(_, flowName, visibleFlows, insideLoop))
    case FlowExpr.Field(target, _) => validateExpr(target, flowName, visibleFlows, insideLoop)
    case FlowExpr.Index(target, index) =>
      validateExpr(target, flowName, visibleFlows, insideLoop) ++
        validateExpr(index, flowName, visibleFlows, insideLoop)
    case FlowExpr.Binary(_, left, right, _) =>
      validateExpr(left, flowName, visibleFlows, insideLoop) ++
        validateExpr(right, flowName, visibleFlows, insideLoop)
    case FlowExpr.Negate(arg, _) => validateExpr(arg, flowName, visibleFlows, insideLoop)
    case FlowExpr.Call(_, calleeName, args) =>
      validateCall(flowName, calleeName, visibleFlows) ++
        args.toVector.flatMap(validateExpr(_, flowName, visibleFlows, insideLoop))
    case FlowExpr.Do(region) =>
      validateRegion(region, flowName, visibleFlows, insideLoop)
    case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
      validateExpr(cond, flowName, visibleFlows, insideLoop) ++
        validateExpr(thenBranch, flowName, visibleFlows, insideLoop) ++
        validateExpr(elseBranch, flowName, visibleFlows, insideLoop)
    case FlowExpr.Match(scrutinee, cases, defaultBranch, _) =>
      validateExpr(scrutinee, flowName, visibleFlows, insideLoop) ++
        cases.toVector.flatMap(arm => validateExpr(arm.body, flowName, visibleFlows, insideLoop)) ++
        defaultBranch.toVector.flatMap(validateExpr(_, flowName, visibleFlows, insideLoop))
    case FlowExpr.Yield(value) =>
      val errs =
        if !insideLoop then Vector(diag(flowName, s"'yield' may only appear inside loop bodies in flow '$flowName'"))
        else Vector.empty
      errs ++ validateExpr(value, flowName, visibleFlows, insideLoop = true)
    case FlowExpr.Recur(args) =>
      val errs =
        if !insideLoop then Vector(diag(flowName, s"'recur' may only appear inside loop bodies in flow '$flowName'"))
        else Vector.empty
      errs ++ args.toVector.flatMap(validateExpr(_, flowName, visibleFlows, insideLoop = true))
    case loop: FlowExpr.Loop => validateLoop(loop, flowName, visibleFlows)

  private def validateCall(flowName: String, calleeName: String, visibleFlows: Set[String]): Vector[Diagnostic] =
    if calleeName.equalsIgnoreCase("Main") then
      Vector(diag(flowName, s"Flow 'Main' cannot be called from flow '$flowName'"))
    else if calleeName == flowName && !callableSymbols.contains(calleeName) && !visibleFlows.contains(flowName) then
      Vector(diag(flowName, s"Recursive calls to flow '$flowName' are unsupported"))
    else if !callableSymbols.contains(calleeName) && !visibleFlows.contains(calleeName) then
      Vector(
        diag(flowName, s"Unknown block, builtin, generated callable, or flow '$calleeName' referenced in flow '$flowName'")
      )
    else Vector.empty

  private def validateRegion(
      region: FlowRegion,
      flowName: String,
      visibleFlows: Set[String],
      insideLoop: Boolean
  ): Vector[Diagnostic] =
    region.statements.toVector.flatMap {
      case FlowStmt.Let(FlowBinding(_, value)) => validateExpr(value, flowName, visibleFlows, insideLoop)
      case FlowStmt.Discard(value)             => validateExpr(value, flowName, visibleFlows, insideLoop)
    } ++ validateExpr(region.result, flowName, visibleFlows, insideLoop)

  /** Loop bodies must terminate with `yield` or `recur` (possibly nested in `if`/`do`). This walker enforces that
    * tail-shape requirement while also recurring into nested expressions to flag misuses elsewhere in the body.
    */
  private def validateLoop(
      loop: FlowExpr.Loop,
      flowName: String,
      visibleFlows: Set[String]
  ): Vector[Diagnostic] =
    val expectedArgs = loop.bindings.length

    def validateTail(expr: FlowExpr): Vector[Diagnostic] = expr match
      case FlowExpr.Yield(value) => validateExpr(value, flowName, visibleFlows, insideLoop = true)
      case FlowExpr.Recur(args) =>
        val arity =
          if args.length != expectedArgs then
            Vector(
              diag(
                flowName,
                s"'recur' in flow '$flowName' expects $expectedArgs argument(s) to match loop-carried bindings, got ${args.length}"
              )
            )
          else Vector.empty
        arity ++ args.toVector.flatMap(validateExpr(_, flowName, visibleFlows, insideLoop = true))
      case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
        validateExpr(cond, flowName, visibleFlows, insideLoop = true) ++
          validateTail(thenBranch) ++ validateTail(elseBranch)
      case FlowExpr.Do(region) =>
        region.statements.toVector.flatMap {
          case FlowStmt.Let(FlowBinding(_, value)) => validateExpr(value, flowName, visibleFlows, insideLoop = true)
          case FlowStmt.Discard(value)             => validateExpr(value, flowName, visibleFlows, insideLoop = true)
        } ++ validateTail(region.result)
      case other =>
        Vector(
          diag(
            flowName,
            s"Loop body in flow '$flowName' must terminate with yield/recur (optionally through if/do), found '$other'"
          )
        )

    loop.bindings.toVector.flatMap(b => validateExpr(b.initialValue, flowName, visibleFlows)) ++
      loop.body.statements.toVector.flatMap {
        case FlowStmt.Let(FlowBinding(_, value)) => validateExpr(value, flowName, visibleFlows, insideLoop = true)
        case FlowStmt.Discard(value)             => validateExpr(value, flowName, visibleFlows, insideLoop = true)
      } ++ validateTail(loop.body.result)
