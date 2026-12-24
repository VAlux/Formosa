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
    session.check(_.verifyBlock(implementation)).result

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
      val failures = targets.flatMap(t => session.flow(t).diagnostics)
      val assumed = session.flows.values.flatMap(_.assumptions).toSet
      // A cache record alone cannot discharge an assumption. Replay its typed implementation with this solver.
      val checked = program.blocks.filter(b => assumed(b.name)).flatMap { block =>
        evidence(block).filter(_.block == block).map(ir => block.name -> verifyBlock(ir, verifier))
      }
      val verified = checked.collect { case (name, Right(_)) => name }.sorted
      val assumptions = assumed.toList.sorted.diff(verified)
      val replayFailures = checked.flatMap(_._2.left.toOption.toList.flatMap(_.report.diagnostics))
      val diagnostics = (failures ++ replayFailures).distinct.map { diagnostic =>
        if assumptions.isEmpty then diagnostic
        else
          diagnostic.copy(detailBlocks =
            diagnostic.detailBlocks :+
              DiagnosticDetail("Assumed block contracts", assumptions.mkString(", "))
          )
      }
      Result.fromDiagnostics(diagnostics, VerificationReport(session.proofs, assumptions, verified))

  private[verification] final case class Attempt(
      result: Either[ProofFailure, Unit],
      properties: List[PropertyReport],
      assumptions: Set[String]
  ):
    def diagnostics: List[Diagnostic] = result.left.toOption.toList.flatMap(_.report.diagnostics)
    def outcome: PropertyOutcome =
      if result.isRight then PropertyOutcome.Proven
      else if properties.exists(_.outcome == PropertyOutcome.Failed) then PropertyOutcome.Failed
      else PropertyOutcome.Inconclusive

  private[verification] final class Session(
      program: ProgramDef, verifier: Verifier, replaced: Option[String] = None
  ):
    private val scope = new VerificationScope(program)
    val flows = mutable.LinkedHashMap.empty[String, Attempt]
    private val contracts = mutable.Map.empty[String, Attempt]

    // Preserve the original verify output, including completion order and explicit proof labels.
    def proofs: List[FlowProof] = flows.toList.collect {
      case (name, attempt) if attempt.result.isRight =>
        val labels = attempt.properties.filterNot(_.kind == PropertyKind.Consistency).map { p =>
          p.description + p.explicitProof.fold("")(proof => s" (explicit proof $proof)")
        }
        FlowProof(name, labels)
    }

    def flow(target: Flow, ancestors: Set[String] = Set.empty): Attempt =
      flows.getOrElseUpdate(target.name, check(_.verifyFlow(target, ancestors)))

    def contract(name: String, clauses: Contract): Attempt =
      contracts.getOrElseUpdate(name, check(_.checkContract(name, clauses)))

    // Each target owns its own boundary. A failed dependency stops that caller without discarding either trace.
    def check(action: VerificationConditionGenerator => Unit): Attempt =
      val properties = mutable.ListBuffer.empty[PropertyReport]
      val assumptions = mutable.Set.empty[String]
      val result = boundary[Either[ProofFailure, Unit]]:
        val checks = new VerificationChecks:
          def abort(message: String, source: Option[SourceRef], outcome: PropertyOutcome): Nothing =
            properties += PropertyReport(PropertyKind.Verification, message, outcome, source)
            val diagnostic = Diagnostic(DiagnosticDomain.verification, message, source)
            break(Left(ProofFailure(DiagnosticReport.one(diagnostic))))

          private def depend(name: String, attempt: Attempt): Unit =
            assumptions ++= attempt.assumptions
            attempt.result.left.foreach { failure =>
              properties += PropertyReport(
                PropertyKind.Verification,
                s"Could not establish contract of $name",
                PropertyOutcome.Inconclusive,
                program.sources.callable(name)
              )
              break(Left(failure))
            }

          def useFlow(target: Flow, ancestors: Set[String]): Unit =
            if replaced.contains(target.name) then
              depend(target.name, contract(target.name, target.contract))
              assumptions += target.name
            else depend(target.name, flow(target, ancestors))

          def assume(block: BlockDef): Unit =
            depend(block.name, contract(block.name, block.contract))
            assumptions += block.name

          private def property(vc: VerificationCondition, kind: PropertyKind, outcome: PropertyOutcome) =
            PropertyReport(kind, vc.description, outcome, vc.source, vc.proof.map(_.name))

          // A witness refutes a proof goal but establishes satisfiability for consistency and path queries.
          private def witness(vc: VerificationCondition, kind: PropertyKind): Option[Map[String, String]] =
            def inconclusive(report: DiagnosticReport): Nothing =
              properties += property(vc, kind, PropertyOutcome.Inconclusive)
                .copy(message = Some(report.diagnostics.head.message))
              break(Left(ProofFailure(report.withFallbackSource(vc.source))))

            def invalid(message: String): Nothing =
              val context = s"$message in ${vc.callable} while checking ${vc.description}"
              inconclusive(DiagnosticReport.one(Diagnostic(DiagnosticDomain.verification, context, vc.source)))

            verifier.verify(vc) match
              case Left(report)                  => inconclusive(report)
              case Right(Unknown(reason))        => invalid(s"Inconclusive verification ($reason)")
              case Right(Unsupported(reason))    => invalid(s"Unsupported verification ($reason)")
              case Right(Proven)                 => None
              case Right(Counterexample(values)) => Some(values)

          def satisfiable(vc: VerificationCondition): Boolean = witness(vc, PropertyKind.Verification).isDefined

          def consistent(vc: VerificationCondition, failure: String): Unit =
            val kind = PropertyKind.Consistency
            if witness(vc, kind).isEmpty then
              properties += property(vc, kind, PropertyOutcome.Failed).copy(message = Some(failure))
              val diagnostic = Diagnostic(DiagnosticDomain.verification, failure, vc.source)
              break(Left(ProofFailure(DiagnosticReport.one(diagnostic))))
            properties += property(vc, kind, PropertyOutcome.Proven)

          def proveAll(conditions: List[VerificationCondition], kind: PropertyKind): Unit =
            // A failed check exits the target immediately. Keep the remaining clauses at this site visible.
            var pending = conditions
            try
              while pending.nonEmpty do
                val vc = pending.head
                pending = pending.tail
                proveOne(vc, kind)
            finally pending.foreach(vc => properties += property(vc, kind, PropertyOutcome.Unchecked))

          private def proveOne(vc: VerificationCondition, kind: PropertyKind): Unit =
            witness(vc, kind) match
              case None => properties += property(vc, kind, PropertyOutcome.Proven)
              case Some(values) =>
                properties += property(vc, kind, PropertyOutcome.Failed).copy(counterexample = Some(values))
                val rows = values.toList.sortBy((name, _) => (name == "result", name)).map((k, v) => s"$k = $v")
                val widths = vc.observations.values
                  .map(_.tpe)
                  .collect {
                    case Int32 => "signed 32-bit"
                    case Int64 => "signed 64-bit"
                  }
                  .toSet
                val details = Vector(DiagnosticDetail("Counterexample", rows.mkString("\n"))) ++
                  Option.when(widths.nonEmpty)(DiagnosticDetail("Arithmetic", widths.toList.sorted.mkString(", ")))
                val diagnostic = Diagnostic(
                  DiagnosticDomain.verification,
                  s"Verification failed in ${vc.callable} while checking ${vc.description}",
                  vc.source,
                  details
                )
                break(Left(ProofFailure(DiagnosticReport.one(diagnostic), Some(values))))

        Right(action(new VerificationConditionGenerator(scope, checks)))
      Attempt(result, properties.toList, assumptions.toSet)
