package verification.antt

import lang.{DiagnosticDomain, Result, SourceRef}

import java.nio.file.{Files, Path}
import scala.collection.mutable
import scala.util.control.NonFatal

/** No directives, declarations, free-form expressions, holes, comments inside a term, or file references. */
private[antt] final class ProofTerm private (val text: String, val source: SourceRef)

private[antt] object ProofTerm:
  private val allowed = Set("done", "sameWord", "sameBit", "addZero", "doubleInvert", "identityProof", "on", "off")
  private val argument = """[vh](0|[1-9][0-9]*)""".r
  private val declaration = """([a-zA-Z][a-zA-Z0-9_]*)\s*=\s*(.+)""".r

  def read(path: Path): Result[Map[String, ProofTerm]] =
    try
      if Files.size(path) > 65536 then Result.failure(DiagnosticDomain.verification, "Proof file exceeds 64 KiB")
      else
        val terms = mutable.Map.empty[String, ProofTerm]
        val errors = Files.readString(path).linesIterator.zipWithIndex.map { (line, i) =>
          val ref = SourceRef(path.toString, i + 1, snippet = Some(line))
          line.trim match
            case "" => Right(())
            case comment if comment.startsWith("//") => Right(())
            case declaration(name, _) if terms.contains(name) =>
              Result.failure(DiagnosticDomain.verification, s"Duplicate proof '$name'", Some(ref))
            case declaration(name, body) if valid(body) =>
              terms(name) = new ProofTerm(body, ref)
              Right(())
            case _ => Result.failure(DiagnosticDomain.verification, "Expected NAME = proof term", Some(ref))
        }
        Result.combine(errors.toList).map(_ => terms.toMap)
    catch case NonFatal(e) =>
      Result.failure(DiagnosticDomain.verification, s"Could not read proof file '$path'. ${e.getMessage}")

  private def valid(text: String): Boolean =
    val tokens = text.replace("(", " ( ").replace(")", " ) ").trim.split("[ \\t]+")
    var depth = 0
    var previous = ""
    val valid = tokens.length <= 256 && tokens.forall { token =>
      val ok = token match
        case "(" =>
          depth += 1
          depth <= 32
        case ")" =>
          depth -= 1
          depth >= 0 && previous != "("
        case name => allowed(name) || argument.matches(name)
      previous = token
      ok
    }
    valid && depth == 0
