package lang.verification

import lang.{Result, SourceRef}

/** Check whether assumptions entail goal. Observations map source names to expressions for counterexamples. */
final case class VerificationCondition(
    callable: String,
    description: String,
    source: Option[SourceRef],
    assumptions: List[Predicate],
    goal: Predicate,
    observations: Map[String, Predicate] = Map.empty,
    proof: Option[ProofRequest] = None
)

enum VerificationResult:
  case Proven
  case Counterexample(values: Map[String, String])
  case Unknown(reason: String)
  case Unsupported(reason: String)

trait Verifier:
  def verify(condition: VerificationCondition): Result[VerificationResult]

object Verifier:
  /** An explicit proof is required even if the automatic solver could discharge the same proposition. */
  def route(automatic: Verifier, explicit: Verifier): Verifier = new Verifier:
    def verify(condition: VerificationCondition): Result[VerificationResult] =
      if condition.proof.isDefined then explicit.verify(condition) else automatic.verify(condition)

trait ConfiguredVerifier extends Verifier:
  def configuration: String

final case class FlowProof(name: String, obligations: List[String])
final case class VerificationReport(
    flows: List[FlowProof],
    assumedBlocks: List[String],
    verifiedBlocks: List[String] = Nil
)
