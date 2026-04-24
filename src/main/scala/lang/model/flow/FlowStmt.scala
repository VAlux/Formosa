package lang.model.flow

import lang.model.flow.Flow.FlowBinding

/** Ordered source-level flow statement.
  *
  * Statements are still expression-oriented: a `Let` binds the value of an expression and `Discard` evaluates an
  * expression for its effects or to ignore an unwanted result.
  */
sealed trait FlowStmt derives CanEqual

object FlowStmt:
  final case class Let(binding: FlowBinding) extends FlowStmt
  final case class Discard(expr: FlowExpr) extends FlowStmt
