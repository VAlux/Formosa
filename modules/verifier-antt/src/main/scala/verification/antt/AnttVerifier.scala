package verification.antt

import lang.{DiagnosticDomain, Result}
import lang.verification.{VerificationCondition, VerificationResult, Verifier}

import java.nio.file.Path
import scala.util.control.NonFatal

/** AnTT is never asked for satisfiability witnesses or automatic proofs. */
final class AnttVerifier private[antt] (
    proofs: Map[String, ProofTerm],
    toolchain: AnttToolchain,
    timeoutSeconds: Int
) extends Verifier:
  def verify(condition: VerificationCondition): Result[VerificationResult] =
    condition.proof match
      case None => Right(VerificationResult.Unsupported("AnTT requires an explicit proof"))
      case Some(request) =>
        proofs.get(request.name) match
          case None =>
            Result.failure(DiagnosticDomain.verification, s"Missing proof '${request.name}'", Some(request.source))
          case Some(body) =>
            try
              val declaration = AnttEncoder.encode(condition, body)
              toolchain.check(declaration, timeoutSeconds).left.map { report =>
                val context = s"Proof '${request.name}' for ${condition.callable} (${condition.description})"
                lang.DiagnosticReport.fromSeq(report.diagnostics.map { d =>
                  d.copy(message = s"$context failed. ${d.message}", source = Some(body.source))
                }).get
              }
            catch case NonFatal(e) =>
              val message = s"Invalid AnTT obligation. ${e.getMessage}"
              Result.failure(DiagnosticDomain.verification, message, condition.source)

object AnttVerifier:
  def load(file: Path, timeoutSeconds: Int): Result[AnttVerifier] =
    if timeoutSeconds <= 0 then Result.failure(DiagnosticDomain.verification, "The AnTT timeout must be positive")
    else
      for
        proofs <- ProofTerm.read(file)
        checker <- AnttToolchain.load(sys.env.get("FORMOSA_ANTT_HOME").filter(_.nonEmpty).map(Path.of(_)))
      yield new AnttVerifier(proofs, checker, timeoutSeconds)
