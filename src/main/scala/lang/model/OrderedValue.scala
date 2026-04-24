package lang.model

import lang.model.flow.Flow.{CallId, OrderedLoopBinding, OrderedRegion}

/** Value form in the ordered IR.
  *
  * Non-atomic computations such as calls, conditionals, and loops remain explicit so codegen can preserve source order,
  * lexical scopes, call-site identity, and loop control semantics.
  */
sealed trait OrderedValue derives CanEqual

object OrderedValue:
  final case class Atom(atom: OrderedAtom) extends OrderedValue

  final case class Call(callId: CallId, callee: String, args: List[OrderedAtom]) extends OrderedValue

  final case class Yield(value: OrderedValue) extends OrderedValue

  final case class Recur(args: List[OrderedAtom]) extends OrderedValue

  final case class Condition(
      cond: OrderedAtom,
      thenBranch: OrderedRegion,
      elseBranch: OrderedRegion,
      requireUnitResult: Boolean = false
  ) extends OrderedValue

  final case class Loop(bindings: List[OrderedLoopBinding], body: OrderedRegion) extends OrderedValue
