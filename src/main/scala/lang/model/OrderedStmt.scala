package lang.model

import lang.model.flow.Flow.OrderedBinding

/** Ordered IR statement preserving source evaluation order. */
sealed trait OrderedStmt derives CanEqual

object OrderedStmt:
  final case class Let(binding: OrderedBinding) extends OrderedStmt
  final case class Discard(value: OrderedValue) extends OrderedStmt
