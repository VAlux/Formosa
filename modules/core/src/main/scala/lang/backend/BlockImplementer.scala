package lang.backend

import lang.{DiagnosticReport, SourceRef}
import lang.model.BlockDef
import lang.model.flow.Flow.StructDef

/** What the author of a block needs to know about the backend language. */
final case class ImplementationRequest(signature: String, types: String, imports: List[String])

enum ImplementationStage:
  case Source, Build, Tests, Proof

final case class FailedExample(test: String, assertion: String, actual: Option[String], expected: Option[String])

final case class ImplementationFailure(
    stage: ImplementationStage,
    report: DiagnosticReport,
    examples: List[FailedExample] = Nil,
    counterexample: Option[Map[String, String]] = None
):
  def at(source: Option[SourceRef]): ImplementationFailure = copy(report = report.withFallbackSource(source))

/** Accepts function blocks written outside the compiler. They pass the same check as generated code. */
trait BlockImplementer:
  def describe(block: BlockDef, structs: List[StructDef]): ImplementationRequest

  /** Checks the rules for a source file and returns it in the form the linker expects. Runs no supplied code. */
  def read(block: BlockDef, structs: List[StructDef], source: String): Either[ImplementationFailure, GeneratedArtifact]

  /** Compiles the artifact and runs the block's tests. */
  def validate(
      block: BlockDef, structs: List[StructDef], artifact: GeneratedArtifact
  ): Either[ImplementationFailure, Unit]
