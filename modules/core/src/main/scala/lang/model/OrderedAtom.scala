package lang.model

import lang.SourceRef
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

  /** Text form of a number or Boolean in an interpolated string. */
  final case class Text(arg: OrderedAtom) extends OrderedAtom

  final case class Struct(fields: List[(String, OrderedAtom)], tpe: FormosaType) extends OrderedAtom
  final case class Field(target: OrderedAtom, name: String) extends OrderedAtom

  /** Array literal after normalization has hoisted every item to an atomic value. `tpe` is an array or a list. */
  final case class Array(items: List[OrderedAtom], tpe: FormosaType) extends OrderedAtom

  /** The first `count` items of a list, or the items after them when `keep` is false. `count` is limited to the list. */
  final case class Part(target: OrderedAtom, count: OrderedAtom, keep: Boolean) extends OrderedAtom

  /** The items of a list ordered by `keys`, a list with one key for each item. Items with equal keys keep their order. */
  final case class Sorted(target: OrderedAtom, keys: OrderedAtom) extends OrderedAtom

  /** Zero-based array indexing after normalization has hoisted both target and index to atoms. `source` is reported
    * when the index is out of range.
    */
  final case class Index(target: OrderedAtom, index: OrderedAtom, source: Option[SourceRef] = None) extends OrderedAtom
