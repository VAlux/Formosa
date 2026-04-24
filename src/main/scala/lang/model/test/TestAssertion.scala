package lang.model.test

import lang.model.flow.FlowExpr

object TestAssertion:
  final case class Bool(expr: FlowExpr) extends TestAssertion
  final case class Compare(lhs: FlowExpr, op: TestCompareOp, rhs: FlowExpr) extends TestAssertion

/** Assertion payload supported by callable tests. */
sealed trait TestAssertion derives CanEqual
