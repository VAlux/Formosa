package lang.verification

import lang.SourceRef
import lang.model.FormosaType

final case class Contract(
    requires: List[ContractClause] = Nil,
    ensures: List[ContractClause] = Nil,
    invariants: List[ContractClause] = Nil,
    decreases: Option[ContractClause] = None
):
  def clauses: List[ContractClause] = requires ++ ensures ++ invariants ++ decreases

  /** The clauses of a block with values in place of constants. */
  def renderInlined: String =
    clauses.map { c =>
      val directive = c.source.snippet.getOrElse("").take(c.source.column.getOrElse(1) - 1).trim
      s"\n  $directive ${c.definition}"
    }.mkString

  def render: String =
    clauses.flatMap(c => c.source :: c.proof.toList.map(_.source))
      .sortBy(_.line).map(s => "\n  " + s.snippet.getOrElse("").trim).mkString

final case class ProofRequest(name: String, source: SourceRef)

/** @param inlined the source text with values in place of constants, if it uses any */
final case class ContractClause(
    predicate: Predicate,
    source: SourceRef,
    proof: Option[ProofRequest] = None,
    inlined: Option[String] = None
):
  def definition: String = inlined.getOrElse(expression)
  def expression: String = source.snippet.getOrElse("").drop(source.column.getOrElse(1) - 1).trim

enum Operator(val token: String, val precedence: Int):
  case Implies extends Operator("implies", 1)
  case Or extends Operator("or", 2)
  case And extends Operator("and", 3)
  case Eq extends Operator("==", 5)
  case Ne extends Operator("!=", 5)
  case Lt extends Operator("<", 6)
  case Le extends Operator("<=", 6)
  case Gt extends Operator(">", 6)
  case Ge extends Operator(">=", 6)
  case Add extends Operator("+", 7)
  case Sub extends Operator("-", 7)
  case Mul extends Operator("*", 8)

  def arithmetic: Boolean = this == Add || this == Sub || this == Mul

/** Shared typed terms for authored contracts and symbolic execution. */
enum Predicate(val tpe: FormosaType):
  case Ref(name: String, sort: FormosaType) extends Predicate(sort)
  case Number(value: Long, sort: FormosaType) extends Predicate(sort)
  case Truth(value: Boolean) extends Predicate(FormosaType.Bool)
  case Neg(arg: Predicate) extends Predicate(arg.tpe)
  case Not(arg: Predicate) extends Predicate(FormosaType.Bool)
  case Binary(op: Operator, left: Predicate, right: Predicate)
      extends Predicate(if op.arithmetic then left.tpe else FormosaType.Bool)
  case Choose(cond: Predicate, yes: Predicate, no: Predicate) extends Predicate(yes.tpe)

  /** Simultaneous substitution. A caller's argument may have the same name as a callee's parameter. */
  def substitute(bindings: Map[String, Predicate]): Predicate = this match
    case Ref(name, _)            => bindings(name)
    case Number(_, _) | Truth(_) => this
    case Neg(arg)                => Neg(arg.substitute(bindings))
    case Not(arg)                => Not(arg.substitute(bindings))
    case Binary(op, l, r)        => Binary(op, l.substitute(bindings), r.substitute(bindings))
    case Choose(c, yes, no)      => Choose(c.substitute(bindings), yes.substitute(bindings), no.substitute(bindings))

  /** Fully parenthesized source, independent of clause locations and whitespace. */
  def canonical: String = this match
    case Ref(name, _)       => name
    case Number(value, d: FormosaType.Finite) => s"${d.id}.${d.variants(value.toInt)}"
    case Number(value, _)   => value.toString
    case Truth(value)       => value.toString
    case Neg(arg)           => s"(-${arg.canonical})"
    case Not(arg)           => s"(not ${arg.canonical})"
    case Binary(op, l, r)   => s"(${l.canonical} ${op.token} ${r.canonical})"
    case Choose(c, yes, no) => s"(if ${c.canonical} then ${yes.canonical} else ${no.canonical})"
