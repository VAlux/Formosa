package lang.model

import lang.model.flow.Flow.{OrderedBinding, OrderedLoopBinding}

/** Ordered IR statement preserving source evaluation order.
  *
  * Everything that generated code declares carries its type from [[lang.types.TypeChecker]]. The types are `using`
  * parameters, so patterns and equality ignore them.
  */
sealed trait OrderedStmt derives CanEqual

/** Statements in their own scope, followed by the values they give to the enclosing statement's names. */
final case class OrderedBlock(statements: List[OrderedStmt], values: List[OrderedAtom])

object OrderedStmt:
  final case class Let(binding: OrderedBinding) extends OrderedStmt
  final case class Discard(value: OrderedValue)(using val tpe: FormosaType) extends OrderedStmt

  /** Runs one block and binds `names` to its values, which have the given `types`. */
  final case class Branch(names: List[String], cond: OrderedAtom, yes: OrderedBlock, no: OrderedBlock)(
      using val types: List[FormosaType]
  ) extends OrderedStmt

  /** Repeats `body` while `cond` holds. `test` computes the condition before every iteration. */
  final case class Repeat(
      bindings: List[OrderedLoopBinding],
      test: List[OrderedStmt],
      cond: OrderedAtom,
      body: OrderedBlock
  ) extends OrderedStmt
