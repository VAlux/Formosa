package lang.verification

import lang.{Diagnostic, Port, SourceRef}

enum GuaranteeStatus:
  case Proven, Conditional, Assumed, Tested, Trusted, Unchecked, Failed, Inconclusive

enum PropertyKind:
  case Requires, Ensures, Invariant, Decreases, Precondition, Bounds, Consistency, Verification

enum PropertyOutcome:
  case Required, Proven, Assumed, Unchecked, Failed, Inconclusive

final case class PropertyReport(
    kind: PropertyKind,
    description: String,
    outcome: PropertyOutcome,
    source: Option[SourceRef],
    explicitProof: Option[String] = None,
    counterexample: Option[Map[String, String]] = None,
    message: Option[String] = None
)

enum EvidenceState:
  case Matching, Missing, Stale, Corrupt

/** Inspection is independent of replay. Only matching records supply an implementation to check. */
enum Inspection[+A]:
  case Matching(value: A)
  case Missing(reason: String)
  case Stale(reason: String)
  case Corrupt(reason: String)

  def state: EvidenceState = this match
    case Matching(_) => EvidenceState.Matching
    case Missing(_)  => EvidenceState.Missing
    case Stale(_)    => EvidenceState.Stale
    case Corrupt(_)  => EvidenceState.Corrupt

  def explanation: Option[String] = this match
    case Matching(_) => None
    case Missing(s)  => Some(s)
    case Stale(s)    => Some(s)
    case Corrupt(s)  => Some(s)

  def toOption: Option[A] = this match
    case Matching(value) => Some(value)
    case _               => None

  def flatMap[B](f: A => Inspection[B]): Inspection[B] = this match
    case Matching(value) => f(value)
    case Missing(s)      => Missing(s)
    case Stale(s)        => Stale(s)
    case Corrupt(s)      => Corrupt(s)

final case class ProofEvidence(
    method: String,
    state: Option[EvidenceState] = None,
    explanation: Option[String] = None,
    replay: Option[PropertyOutcome] = None
)

final case class TestEvidence(names: List[String], harness: Option[EvidenceState] = None):
  def confirmed: Boolean = names.nonEmpty && harness.contains(EvidenceState.Matching)

final case class CallableReport(
    name: String,
    kind: String,
    inputs: List[Port],
    output: Port,
    source: Option[SourceRef],
    effects: List[String],
    dependencies: List[String],
    origin: String,
    status: GuaranteeStatus,
    assumptions: List[String],
    properties: List[PropertyReport],
    proof: Option[ProofEvidence],
    tests: TestEvidence
):
  def signature: String = s"$name(${inputs.map(_.tpe.render).mkString(", ")}) -> ${output.tpe.render}"

final case class ProofRequirement(name: String, satisfied: Boolean, reason: Option[String])

final case class GuaranteeReport(
    program: String,
    callables: List[CallableReport],
    trustedInfrastructure: List[String],
    diagnostics: List[Diagnostic],
    requirements: List[ProofRequirement],
    exported: Option[lang.backend.ExportIdentity] = None
):
  val summary: Map[GuaranteeStatus, Int] = callables.groupMapReduce(_.status)(_ => 1)(_ + _).withDefaultValue(0)
  def success: Boolean =
    diagnostics.isEmpty && summary(GuaranteeStatus.Failed) == 0 && summary(GuaranteeStatus.Inconclusive) == 0 &&
      requirements.forall(_.satisfied)
