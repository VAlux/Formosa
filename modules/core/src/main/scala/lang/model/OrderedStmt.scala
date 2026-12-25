package lang.model

import lang.model.flow.Flow.{OrderedBinding, OrderedLoopBinding}

/** Ordered IR statement preserving source evaluation order. */
sealed trait OrderedStmt derives CanEqual

/** Statements in their own scope, followed by the values they give to the enclosing statement's names. */
final case class OrderedBlock(statements: List[OrderedStmt], values: List[OrderedAtom])

object OrderedStmt:
  final case class Let(binding: OrderedBinding) extends OrderedStmt
  final case class Discard(value: OrderedValue) extends OrderedStmt

  /** Runs one block and binds `names` to its values. */
  final case class Branch(names: List[String], cond: OrderedAtom, yes: OrderedBlock, no: OrderedBlock)
      extends OrderedStmt

  /** Repeats `body` while `cond` holds. `test` computes the condition before every iteration. */
  final case class Repeat(
      bindings: List[OrderedLoopBinding],
      test: List[OrderedStmt],
      cond: OrderedAtom,
      body: OrderedBlock
  ) extends OrderedStmt
