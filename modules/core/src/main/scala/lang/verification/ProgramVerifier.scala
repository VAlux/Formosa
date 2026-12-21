package lang.verification

import lang.*
import lang.model.FormosaType.{Int32, Int64}
import lang.model.flow.Flow
import lang.verification.VerificationResult.*

import scala.collection.mutable
import scala.util.boundary
import scala.util.boundary.break

/** A verification session is scoped to one resolved program. Only completed proofs may be reused. */
object ProgramVerifier:
  final case class ProofFailure(report: DiagnosticReport, counterexample: Option[Map[String, String]] = None)

  def verifyBlock(implementation: BlockImplementation, verifier: Verifier): Either[ProofFailure, Unit] =
    val session = new Session(ProgramDef(blocks = Nil), verifier)
    session.check(_.verifyBlock(implementation))

  def verify(
      program: ProgramDef,
      verifier: Verifier,
      flow: Option[String] = None,
      evidence: BlockDef => Option[BlockImplementation] = _ => None
  ): Result[VerificationReport] =
    val targets = flow match
      case None       => program.flows.filter(_.contract.ensures.nonEmpty)
      case Some(name) => program.flows.filter(_.name == name)
    val names = program.flows.map(_.name) ++ program.blocks.map(_.name) ++ program.builtins.map(_.name)
    if targets.isEmpty then
      Result.failure(
        DiagnosticDomain.verification,
        flow.fold("No flows declare @ensures")(name => s"Unknown flow '$name'")
      )
    else if targets.exists(_.contract.ensures.isEmpty) then
      Result.failure(DiagnosticDomain.verification, s"Flow '${targets.head.name}' must declare @ensures")
    else if names.distinct.length != names.length then
      Result.failure(DiagnosticDomain.verification, "Verification requires unambiguous callable names")
    else
      val session = new Session(program, verifier)
      val failures = targets.flatMap(t => session.run(t).left.toOption.toList.flatMap(_.diagnostics))
      // A cache record alone cannot discharge an assumption. Replay its typed implementation with this solver.
      val checked = program.blocks.filter(b => session.assumed(b.name)).flatMap { block =>
        evidence(block).filter(_.block == block).map(ir => block.name -> verifyBlock(ir, verifier))
      }
      val verified = checked.collect { case (name, Right(_)) => name }.sorted
      val assumptions = session.assumed.toList.sorted.diff(verified)
      val replayFailures = checked.flatMap(_._2.left.toOption.toList.flatMap(_.report.diagnostics))
      val diagnostics = (failures ++ replayFailures).distinct.map { diagnostic =>
        if assumptions.isEmpty then diagnostic
        else
          diagnostic.copy(detailBlocks =
            diagnostic.detailBlocks :+
              DiagnosticDetail("Assumed block contracts", assumptions.mkString(", "))
          )
      }
      Result.fromDiagnostics(diagnostics, VerificationReport(session.proofs.values.toList, assumptions, verified))

  private final class Session(program: ProgramDef, verifier: Verifier):
    val proofs = mutable.LinkedHashMap.empty[String, FlowProof]
    val assumed = mutable.Set.empty[String]

    def run(target: Flow): Result[Unit] = check(_.verifyFlow(target, Set.empty)).left.map(_.report)

    def check(action: VerificationConditionGenerator => Unit): Either[ProofFailure, Unit] = boundary:
      def abort(report: DiagnosticReport): Nothing = break(Left(ProofFailure(report)))

      // Only a definitive proof or a concrete witness can advance symbolic execution.
      def witness(condition: VerificationCondition): Option[Map[String, String]] =
        verifier.verify(condition) match
          case Left(report)                  => abort(report.withFallbackSource(condition.source))
          case Right(Unknown(reason))        => fail(condition, s"Inconclusive verification ($reason)")
          case Right(Unsupported(reason))    => fail(condition, s"Unsupported verification ($reason)")
          case Right(Proven)                 => None
          case Right(Counterexample(values)) => Some(values)

      def fail(
          condition: VerificationCondition,
          message: String,
          details: Vector[DiagnosticDetail] = Vector.empty,
          counterexample: Option[Map[String, String]] = None
      ): Nothing =
        val diagnostic = Diagnostic(
          DiagnosticDomain.verification,
          s"$message in ${condition.callable} while checking ${condition.description}",
          condition.source,
          details
        )
        break(Left(ProofFailure(DiagnosticReport.one(diagnostic), counterexample)))

      def prove(condition: VerificationCondition): Unit =
        witness(condition).foreach { values =>
          val rows = values.toList.sortBy((name, _) => (name == "result", name)).map((k, v) => s"$k = $v")
          val widths = condition.observations.values
            .map(_.tpe)
            .collect {
              case Int32 => "signed 32-bit"
              case Int64 => "signed 64-bit"
            }
            .toSet
          val details = Vector(DiagnosticDetail("Counterexample", rows.mkString("\n"))) ++
            Option.when(widths.nonEmpty)(DiagnosticDetail("Arithmetic", widths.toList.sorted.mkString(", ")))
          fail(condition, "Verification failed", details, Some(values))
        }

      // A counterexample to false is a witness for the conjunction of the assumptions.
      def satisfiable(condition: VerificationCondition): Boolean =
        witness(condition).isDefined

      val generator = new VerificationConditionGenerator(program, prove, satisfiable, abort, proofs, assumed)
      action(generator)
      Right(())
