package lang.parser

import lang.{Diagnostic, DiagnosticDomain, SourceRef}
import lang.model.flow.Flow.FlowRegion
import lang.model.flow.{Flow, FlowExpr, FlowStmt}
import lang.model.test.{TestAssertion, TestStmt}

/** Reports loop control (`yield` and `recur`) in places where it has no loop to act on. [[lang.types.TypeChecker]]
  * covers everything else.
  */
private[parser] final class FlowSemanticChecker(flowSource: String => Option[SourceRef]):

  def check(flow: Flow): Vector[Diagnostic] =
    val tests = flow.tests.flatMap(_.statements).flatMap {
      case TestStmt.Flow(stmt)                                => FlowStmt.expressions(stmt)
      case TestStmt.Expect(TestAssertion.Bool(value), _)      => List(value)
      case TestStmt.Expect(TestAssertion.Compare(a, _, b), _) => List(a, b)
    }
    (flow.statements.flatMap(FlowStmt.expressions) ++ tests).toVector.flatMap(validateExpr(_, flow.name))

  private def diag(flowName: String, message: String, at: FlowExpr): Diagnostic =
    Diagnostic(DiagnosticDomain.parsing, message, at.info.source.orElse(flowSource(flowName)))

  private def validateExpr(
      expr: FlowExpr,
      flowName: String,
      insideLoop: Boolean = false
  ): Vector[Diagnostic] = expr match
    case FlowExpr.Var(_) | FlowExpr.Literal(_) => Vector.empty
    case FlowExpr.StructLiteral(fields) =>
      fields.toVector.flatMap((_, value) => validateExpr(value, flowName, insideLoop))
    case FlowExpr.StructUpdate(base, fields, _, _) =>
      validateExpr(base, flowName, insideLoop) ++
        fields.toVector.flatMap((_, value) => validateExpr(value, flowName, insideLoop))
    case FlowExpr.ArrayLiteral(items, _, _) =>
      items.toVector.flatMap(validateExpr(_, flowName, insideLoop))
    case FlowExpr.Method(target, _, args, _, _) =>
      (target :: args).toVector.flatMap(validateExpr(_, flowName, insideLoop))
    case FlowExpr.Lambda(_, body)  => validateExpr(body, flowName)
    case FlowExpr.Field(target, _) => validateExpr(target, flowName, insideLoop)
    case FlowExpr.Index(target, index, _) =>
      validateExpr(target, flowName, insideLoop) ++
        validateExpr(index, flowName, insideLoop)
    case FlowExpr.Binary(_, left, right, _) =>
      validateExpr(left, flowName, insideLoop) ++
        validateExpr(right, flowName, insideLoop)
    case FlowExpr.Negate(arg, _)      => validateExpr(arg, flowName, insideLoop)
    case FlowExpr.Format(parts, _, _) => parts.toVector.flatMap(validateExpr(_, flowName, insideLoop))
    case FlowExpr.Call(_, _, args) =>
      args.toVector.flatMap(validateExpr(_, flowName, insideLoop))
    case FlowExpr.Do(region) =>
      validateRegion(region, flowName, insideLoop)
    case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
      validateExpr(cond, flowName, insideLoop) ++
        validateExpr(thenBranch, flowName, insideLoop) ++
        validateExpr(elseBranch, flowName, insideLoop)
    case FlowExpr.Match(scrutinee, cases, defaultBranch, _) =>
      validateExpr(scrutinee, flowName, insideLoop) ++
        cases.toVector.flatMap(arm => validateExpr(arm.body, flowName, insideLoop)) ++
        defaultBranch.toVector.flatMap(validateExpr(_, flowName, insideLoop))
    case FlowExpr.Yield(value) =>
      val errs =
        if !insideLoop then
          Vector(diag(flowName, s"'yield' may only appear inside loop bodies in flow '$flowName'", expr))
        else Vector.empty
      errs ++ validateExpr(value, flowName, insideLoop = true)
    case FlowExpr.Recur(args) =>
      val errs =
        if !insideLoop then
          Vector(diag(flowName, s"'recur' may only appear inside loop bodies in flow '$flowName'", expr))
        else Vector.empty
      errs ++ args.toVector.flatMap(validateExpr(_, flowName, insideLoop = true))
    case loop: FlowExpr.Loop => validateLoop(loop, flowName)

  private def validateRegion(
      region: FlowRegion,
      flowName: String,
      insideLoop: Boolean
  ): Vector[Diagnostic] =
    region.statements.toVector
      .flatMap(FlowStmt.expressions)
      .flatMap(validateExpr(_, flowName, insideLoop)) ++ validateExpr(region.result, flowName, insideLoop)

  /** Loop bodies must terminate with `yield` or `recur` (possibly nested in `if`/`do`). This walker enforces that
    * tail-shape requirement while also recurring into nested expressions to flag misuses elsewhere in the body.
    */
  private def validateLoop(
      loop: FlowExpr.Loop,
      flowName: String
  ): Vector[Diagnostic] =
    def validateTail(expr: FlowExpr): Vector[Diagnostic] = expr match
      case FlowExpr.Yield(value) => validateExpr(value, flowName, insideLoop = true)
      case FlowExpr.Recur(args)  => args.toVector.flatMap(validateExpr(_, flowName, insideLoop = true))
      case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
        validateExpr(cond, flowName, insideLoop = true) ++
          validateTail(thenBranch) ++ validateTail(elseBranch)
      case FlowExpr.Do(region) =>
        region.statements.toVector
          .flatMap(FlowStmt.expressions)
          .flatMap(validateExpr(_, flowName, insideLoop = true)) ++ validateTail(region.result)
      case other =>
        Vector(
          diag(
            flowName,
            s"Loop body in flow '$flowName' must terminate with yield/recur (optionally through if/do), found '$other'",
            other
          )
        )

    loop.bindings.toVector.flatMap(b => validateExpr(b.initialValue, flowName)) ++
      loop.body.statements.toVector
        .flatMap(FlowStmt.expressions)
        .flatMap(validateExpr(_, flowName, insideLoop = true)) ++ validateTail(loop.body.result)
