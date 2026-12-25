package lang.model

import lang.model.flow.{FlowLiteral, FlowOperator}

/** Atomic value in the normalized ordered IR.
  *
  * Atoms are side-effect-free and can be safely embedded as call arguments, field targets, and struct literal fields.
  */
sealed trait OrderedAtom derives CanEqual

object OrderedAtom:
  final case class Var(name: String) extends OrderedAtom
  final case class Literal(value: FlowLiteral) extends OrderedAtom
  final case class Equal(left: OrderedAtom, right: OrderedAtom) extends OrderedAtom
  final case class Binary(op: FlowOperator, left: OrderedAtom, right: OrderedAtom) extends OrderedAtom
  final case class Negate(arg: OrderedAtom) extends OrderedAtom
  final case class Struct(fields: List[(String, OrderedAtom)]) extends OrderedAtom
  final case class Field(target: OrderedAtom, name: String) extends OrderedAtom

  /** Fixed-size array literal after normalization has hoisted every item to an atomic value. */
  final case class Array(items: List[OrderedAtom]) extends OrderedAtom

  /** Zero-based array indexing after normalization has hoisted both target and index to atoms. */
  final case class Index(target: OrderedAtom, index: OrderedAtom) extends OrderedAtom
