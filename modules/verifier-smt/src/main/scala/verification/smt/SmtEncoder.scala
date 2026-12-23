package verification.smt

import lang.model.FormosaType
import lang.model.FormosaType.{Bool, Int32, Int64}
import lang.verification.{Operator, Predicate, VerificationCondition}
import lang.verification.Predicate.*

import scala.collection.mutable

private[smt] final case class Observation(id: String, name: String, tpe: FormosaType)
private[smt] final case class SmtQuery(script: String, observations: List[Observation]):
  def modelRequest: Option[String] =
    Option.when(observations.nonEmpty)(observations.map(_.id).mkString("(get-value (", " ", "))"))

private[smt] object SmtEncoder:
  def width(tpe: FormosaType): Int = tpe match
    case domain: FormosaType.Finite => math.max(1, 32 - Integer.numberOfLeadingZeros(domain.variants.size - 1))
    case Int32 => 32
    case Int64 => 64
    case other => throw IllegalArgumentException(s"Unsupported bitvector type $other")

  private def sort(tpe: FormosaType): String =
    if tpe == Bool then "Bool" else s"(_ BitVec ${width(tpe)})"

  private def operator(op: Operator): String = op match
    case Operator.Eq      => "="
    case Operator.Ne      => "distinct"
    case Operator.Lt      => "bvslt"
    case Operator.Le      => "bvsle"
    case Operator.Gt      => "bvsgt"
    case Operator.Ge      => "bvsge"
    case Operator.Add     => "bvadd"
    case Operator.Sub     => "bvsub"
    case Operator.Mul     => "bvmul"
    case Operator.And     => "and"
    case Operator.Or      => "or"
    case Operator.Implies => "=>"

  def encode(condition: VerificationCondition): SmtQuery =
    val symbols = mutable.LinkedHashMap.empty[Predicate.Ref, String]
    def term(expr: Predicate): String = expr match
      case ref: Ref     => symbols.getOrElseUpdate(ref, s"v${symbols.size}")
      case Truth(value) => value.toString
      case Number(value, tpe) =>
        val bits = width(tpe)
        val unsigned = BigInt(value).mod(BigInt(1) << bits)
        s"(_ bv$unsigned $bits)"
      case Not(arg)              => s"(not ${term(arg)})"
      case Neg(arg)              => s"(bvneg ${term(arg)})"
      case Binary(op, l, r)      => s"(${operator(op)} ${term(l)} ${term(r)})"
      case Choose(cond, yes, no) => s"(ite ${term(cond)} ${term(yes)} ${term(no)})"

    val assertions = (Not(condition.goal) :: condition.assumptions).map(p => s"(assert ${term(p)})")
    val observations = condition.observations.toList.sortBy(_._1).zipWithIndex.map { case ((name, expr), index) =>
      val id = s"o$index"
      Observation(id, name, expr.tpe) -> s"(define-fun $id () ${sort(expr.tpe)} ${term(expr)})"
    }
    val declarations = symbols.iterator.map((ref, id) => s"(declare-const $id ${sort(ref.tpe)})").toList
    // Constrain every free enum symbol, even those introduced by calls or observations.
    val bounds = symbols.iterator.collect {
      case (Ref(_, domain: FormosaType.Finite), id) =>
        val last = domain.variants.size - 1
        s"(assert (bvule $id (_ bv$last ${width(domain)})))"
    }.toList
    val cmds = List("(set-logic QF_BV)", "(set-option :produce-models true)") ++
      declarations ++ bounds ++ observations.map(_._2) ++ assertions :+ "(check-sat)"
    SmtQuery(cmds.mkString("\n"), observations.map(_._1))
