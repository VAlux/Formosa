package verification.antt

import lang.model.FormosaType
import lang.model.FormosaType.{Bool, Int32, Int64}
import lang.verification.{Operator, Predicate, VerificationCondition}
import lang.verification.Predicate.*

import scala.collection.mutable

/** Generate the entire declaration from the typed VC. The proof file supplies only an application term. */
private[antt] object AnttEncoder:
  private val imports = """from Formosa.Types use Bit, off, on, bit, end
    |from Formosa.Int32 use Int32, width32
    |from Formosa.Int64 use Int64, width64
    |from Formosa.Expressions use choose, both, either, invert, implies, equalBit, equalWord, signedLess
    |from Formosa.Evaluation use addCarry, minus, times, zeros
    |from Formosa.Contracts use Holds, done, sameBit, sameWord, doubleInvert, addZero, wordZero
    |from Formosa.Flow use Given, identityProof""".stripMargin

  private def sort(tpe: FormosaType): String = tpe match
    case Bool  => "Bit"
    case Int32 => "Int32"
    case Int64 => "Int64"
    case other => throw IllegalArgumentException(s"Unsupported AnTT type $other")

  private def literal(value: Long, tpe: FormosaType): String =
    val width = tpe match
      case Int32 => 32
      case Int64 => 64
      case _     => throw IllegalArgumentException("Expected an integer literal")
    if value == 0 then return s"(wordZero width$width)"
    (0 until width).foldRight("end") { (i, rest) =>
      val bit = if ((value >>> i) & 1L) == 0 then "off" else "on"
      s"(bit $bit $rest)"
    }

  def encode(condition: VerificationCondition, body: ProofTerm): String =
    val symbols = mutable.LinkedHashMap.empty[Predicate.Ref, String]
    def term(expr: Predicate): String = expr match
      case ref: Ref => symbols.getOrElseUpdate(ref, s"v${symbols.size}")
      case Truth(b) => if b then "on" else "off"
      case Number(value, tpe) => literal(value, tpe)
      case Not(x) => s"(invert ${term(x)})"
      case Neg(x) =>
        val value = term(x)
        s"(minus (zeros $value) $value)"
      case Choose(c, y, n) => s"(choose ${term(c)} ${term(y)} ${term(n)})"
      case Binary(op, l, r) =>
        val a = term(l)
        val b = term(r)
        def equal = if l.tpe == Bool then s"(equalBit $a $b)" else s"(equalWord $a $b)"
        op match
          case Operator.Implies => s"(implies $a $b)"
          case Operator.Or      => s"(either $a $b)"
          case Operator.And     => s"(both $a $b)"
          case Operator.Eq      => equal
          case Operator.Ne      => s"(invert $equal)"
          case Operator.Lt      => s"(signedLess off $a $b)"
          case Operator.Gt      => s"(signedLess off $b $a)"
          case Operator.Le      => s"(invert (signedLess off $b $a))"
          case Operator.Ge      => s"(invert (signedLess off $a $b))"
          case Operator.Add     => s"(addCarry off $a $b)"
          case Operator.Sub     => s"(minus $a $b)"
          case Operator.Mul     => s"(times $a $b)"

    val goal = term(condition.goal)
    val facts = condition.assumptions.map(term)
    val conclusion = facts.foldRight(s"Holds $goal")((p, rest) => s"Given $p ($rest)")
    val variables = symbols.iterator.map((ref, id) => s"($id : ${sort(ref.tpe)}) → ").mkString
    val args = symbols.values.toList ++ facts.indices.map(i => s"h$i")
    val head = ("goal" :: args).mkString(" ")
    s"$imports\n\npub goal : $variables$conclusion\n$head = ${body.text}\n"
