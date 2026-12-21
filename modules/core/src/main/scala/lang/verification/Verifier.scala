package lang.verification

import lang.{Result, SourceRef}

/** Check whether assumptions entail goal. Observations map source names to expressions for counterexamples. */
final case class VerificationCondition(
    callable: String,
    description: String,
    source: Option[SourceRef],
    assumptions: List[Predicate],
    goal: Predicate,
    observations: Map[String, Predicate] = Map.empty
)

enum VerificationResult:
  case Proven
  case Counterexample(values: Map[String, String])
  case Unknown(reason: String)
  case Unsupported(reason: String)

trait Verifier:
  def verify(condition: VerificationCondition): Result[VerificationResult]

final case class FlowProof(name: String, obligations: List[String])
final case class VerificationReport(flows: List[FlowProof], assumedBlocks: List[String])
