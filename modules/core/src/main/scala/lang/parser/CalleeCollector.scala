package lang.parser

import lang.model.flow.Flow.CallableTest
import lang.model.flow.{FlowExpr, FlowStmt}
import lang.model.test.{TestAssertion, TestStmt}

/** Collects the set of callee names referenced from flow expressions, statements, and tests.
  *
  * Used by the import resolver and the test-runner to determine which assets/builtins a flow transitively depends on
  * so that only the required compilation/test artifacts are produced.
  */
private[lang] object CalleeCollector:

  private def collectExprCallees(expr: FlowExpr): Set[String] = expr match
    case FlowExpr.Var(_) | FlowExpr.Literal(_) => Set.empty
    case FlowExpr.StructLiteral(fields)        => fields.flatMap((_, value) => collectExprCallees(value)).toSet
    case FlowExpr.StructUpdate(base, fields, _, _) =>
      collectExprCallees(base) ++ fields.flatMap((_, value) => collectExprCallees(value))
    case FlowExpr.ArrayLiteral(items, _, _)    => items.flatMap(collectExprCallees).toSet
    case FlowExpr.Method(target, _, args, _, _) => (target :: args).flatMap(collectExprCallees).toSet
    case FlowExpr.Lambda(_, body)              => collectExprCallees(body)
    case FlowExpr.Field(target, _)             => collectExprCallees(target)
    case FlowExpr.Index(target, index, _)      => collectExprCallees(target) ++ collectExprCallees(index)
    case FlowExpr.Binary(_, left, right, _)    => collectExprCallees(left) ++ collectExprCallees(right)
    case FlowExpr.Negate(arg, _)               => collectExprCallees(arg)
    case FlowExpr.Format(parts, _, _)          => parts.flatMap(collectExprCallees).toSet
    case FlowExpr.Call(_, calleeName, args)    => Set(calleeName) ++ args.flatMap(collectExprCallees)
    case FlowExpr.Do(region) =>
      region.statements.flatMap(collectStmtCallees).toSet ++ collectExprCallees(region.result)
    case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
      collectExprCallees(cond) ++ collectExprCallees(thenBranch) ++ collectExprCallees(elseBranch)
    case FlowExpr.Match(scrutinee, cases, defaultBranch, _) =>
      collectExprCallees(scrutinee) ++
        cases.flatMap(arm => collectExprCallees(arm.body)).toSet ++
        defaultBranch.toSet.flatMap(collectExprCallees)
    case FlowExpr.Yield(value) => collectExprCallees(value)
    case FlowExpr.Recur(args)  => args.flatMap(collectExprCallees).toSet
    case FlowExpr.Loop(bindings, body) =>
      bindings.flatMap(binding => collectExprCallees(binding.initialValue)).toSet ++
        body.statements.flatMap(collectStmtCallees).toSet ++
        collectExprCallees(body.result)

  def collectStmtCallees(stmt: FlowStmt): Set[String] = FlowStmt.expressions(stmt).flatMap(collectExprCallees).toSet

  def collectTestCallees(test: CallableTest): Set[String] =
    test.statements.flatMap {
      case TestStmt.Flow(stmt)                                => collectStmtCallees(stmt)
      case TestStmt.Expect(TestAssertion.Bool(expr), _)       => collectExprCallees(expr)
      case TestStmt.Expect(TestAssertion.Compare(lhs, _, rhs), _) =>
        collectExprCallees(lhs) ++ collectExprCallees(rhs)
    }.toSet
