package verification.smt

import lang.{DiagnosticDomain, Result}
import lang.verification.{VerificationCondition, VerificationResult, ConfiguredVerifier}
import lang.verification.VerificationResult.*

final class Z3Verifier(timeoutSeconds: Int = 10, toolchain: Z3Toolchain = Z3Toolchain.system)
    extends ConfiguredVerifier:
  def configuration: String = s"z3:qf-bv-v1:timeout=$timeoutSeconds:${toolchain.identity}"

  def verify(condition: VerificationCondition): Result[VerificationResult] =
    if condition.proof.isDefined then return Right(Unsupported("explicit proof requires --proofs"))
    if timeoutSeconds <= 0 then
      return Result.failure(DiagnosticDomain.verification, "The Z3 timeout must be positive", condition.source)

    val query = SmtEncoder.encode(condition)
    toolchain.run(query.script, query.modelRequest, timeoutSeconds).flatMap {
      case None => Right(Unknown(s"Z3 timed out after $timeoutSeconds seconds"))
      case Some(response) =>
        def invalid = Result.failure(
          DiagnosticDomain.verification,
          s"Invalid Z3 response for ${condition.callable}. ${response.take(500)}",
          condition.source
        )
        response.trim.split("\\s+", 2).toList match
          case "unsat" :: Nil                             => Right(Proven)
          case "unknown" :: Nil                           => Right(Unknown("Z3 returned unknown"))
          case "sat" :: Nil if query.observations.isEmpty => Right(Counterexample(Map.empty))
          case "sat" :: model :: Nil if query.observations.nonEmpty =>
            SmtModelDecoder.decode(model, query.observations) match
              case Some(values) => Right(Counterexample(values))
              case None         => invalid
          case _ => invalid
    }
