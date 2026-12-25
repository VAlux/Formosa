package lang.verification

import lang.*
import lang.model.{AssetReferences, BlockKind}
import lang.model.flow.OrderedFlow
import lang.verification.GuaranteeStatus.*
import versioning.cas.BlockOrigin
import lang.verification.ProgramVerifier.{Attempt, Session}

/** The current verified record includes a generation harness result. A test receipt alone cannot supply an IR. */
final case class BlockEvidence(
    implementation: Inspection[BlockImplementation] = Inspection.Missing("No implementation proof"),
    harness: Option[EvidenceState] = None,
    origin: Option[BlockOrigin] = None
)

object GuaranteeReporter:
  def collect(
      program: ProgramDef,
      path: String,
      verifier: Verifier,
      required: List[String] = Nil,
      trustedInfrastructure: List[String] = Nil,
      inspect: BlockDef => BlockEvidence = _ => BlockEvidence(),
      library: Boolean = false,
      exported: Option[lang.backend.ExportIdentity] = None
  ): Result[GuaranteeReport] =
    val names = program.flows.map(_.name) ++ program.blocks.map(_.name) ++
      program.builtins.map(_.name) ++ program.generatedCallables.map(_.name)
    if names.distinct.size != names.size then
      return Result.failure(DiagnosticDomain.verification, "Verification requires unambiguous callable names")

    val replaced = exported.flatMap(_.replaced)
    val missing = "Hand-written replacement has no matching implementation proof"
    def testsFor(names: List[String], harness: Option[EvidenceState] = None) =
      TestEvidence(names, if exported.nonEmpty && names.nonEmpty then Some(EvidenceState.Matching) else harness)
    val inventory = if exported.nonEmpty then
      Right(ProgramTrace.fromRoots(program, program.orderedFlows.filter(_.name == exported.get.root)))
    else if library then
      val contracted = program.flows.filter(_.contract.clauses.nonEmpty).map(_.name).toSet
      val targets = program.orderedFlows.filter(f => contracted(f.name))
      Right(ProgramTrace.fromRoots(program, targets))
    else ProgramTrace.from(program)
    inventory.map { trace =>
      val main = program.orderedFlows.find(_.name.equalsIgnoreCase("Main"))
      val dependencies = (trace.flows ++ main.map(f => f.name -> f)).view.mapValues(OrderedFlow.getCalleeNames).toMap
      val called = dependencies.values.flatten.toSet
      val flows = program.flows.filter(f => dependencies.contains(f.name))
      val session = new Session(program, verifier, replaced)
      val diagnostics = List.newBuilder[Diagnostic]

      // Symbolic execution can avoid a syntactically reachable branch. Only actual proof dependencies count.
      val checks = flows.map { flow =>
        val attempt =
          if flow.contract.ensures.nonEmpty && !replaced.contains(flow.name) then session.flow(flow)
          else session.contract(flow.name, flow.contract)
        diagnostics ++= attempt.diagnostics
        flow.name -> attempt
      }.toMap
      val assumed = checks.values.flatMap(_.assumptions).toSet

      val blocks = program.blocks.filter(b => trace.blocks.contains(b.name)).map { block =>
        val name = block.name
        val (kind, origin, deps) = block.kind match
          case BlockKind.StaticAsset(_, _, content) => ("staticAsset", "source", AssetReferences.extract(content))
          case BlockKind.Asset(_, _)                => ("asset", "generated", Nil)
          case BlockKind.Function                   => (if block.isEffect then "effect" else "block", "generated", Nil)
        val contract = session.contract(name, block.contract)
        val evidence =
          if replaced.contains(name) then BlockEvidence(Inspection.Missing(missing))
          else block.kind match
            case BlockKind.Function             => inspect(block)
            case BlockKind.Asset(_, _)          => BlockEvidence(origin = inspect(block).origin)
            case BlockKind.StaticAsset(_, _, _) => BlockEvidence()
        val record = evidence.implementation.flatMap { ir =>
          if ir.block == block then Inspection.Matching(ir)
          else Inspection.Stale("Implementation belongs to a different block definition")
        }
        val replay = record.toOption.map(ir => session.check(_.verifyBlock(ir)))
        val attempts = contract :: replay.toList
        diagnostics ++= attempts.flatMap(_.diagnostics)
        val tests = testsFor(block.tests.map(_.name), evidence.harness)
        val status = classify(attempts) {
          if replay.nonEmpty then Proven
          else if assumed(name) || replaced.contains(name) then Assumed
          else if tests.confirmed then Tested
          else Unchecked
        }
        val proof = Option.when(block.contract.ensures.nonEmpty || record.state != EvidenceState.Missing) {
          ProofEvidence("implementation", Some(record.state), record.explanation, replay.map(_.outcome))
        }
        CallableReport(
          name,
          kind,
          block.inputs,
          block.output,
          program.sources.callable(name),
          block.effectiveEffects.toList.sorted,
          deps.sorted,
          if replaced.contains(name) then "replacement" else if replay.isDefined then "verifiedIR"
          else if evidence.origin.contains(BlockOrigin.Supplied) then BlockOrigin.Supplied.id
          else origin,
          status,
          Nil,
          properties(block.contract, attempts.flatMap(_.properties).distinct, status),
          proof,
          tests
        )
      }
      val discharged = blocks.collect { case b if b.status == Proven => b.name }.toSet

      val flowReports = flows.map { flow =>
        val attempt = checks(flow.name)
        val remaining = (attempt.assumptions -- discharged).toList.sorted
        val status = classify(List(attempt)) {
          if replaced.contains(flow.name) then Assumed
          else if flow.contract.ensures.isEmpty then Unchecked
          else if remaining.nonEmpty then Conditional
          else Proven
        }
        CallableReport(
          flow.name,
          "flow",
          flow.inputs,
          flow.output,
          program.sources.callable(flow.name),
          flow.effectiveEffects.toList.sorted,
          dependencies(flow.name).toList.sorted,
          if replaced.contains(flow.name) then "replacement" else "source",
          status,
          remaining,
          properties(flow.contract, attempt.properties, status),
          if replaced.contains(flow.name) then
            Some(ProofEvidence("implementation", Some(EvidenceState.Missing), Some(missing)))
          else Option.when(flow.contract.ensures.nonEmpty)(ProofEvidence("flow")),
          testsFor(flow.tests.map(_.name))
        )
      }

      def trusted(name: String, kind: String, inputs: List[Port], output: Port, origin: String, effects: Set[String]) =
        CallableReport(
          name,
          kind,
          inputs,
          output,
          program.sources.callable(name),
          effects.toList.sorted,
          Nil,
          origin,
          Trusted,
          Nil,
          Nil,
          None,
          TestEvidence(Nil)
        )

      val builtins = trace.builtins.values.map { b =>
        trusted(b.name, "builtin", b.inputs, b.output, "runtime", b.effectiveEffects)
      }
      val generated = program.generatedCallables.filter(g => called(g.name)).map { g =>
        trusted(g.name, "generated", g.inputs, g.output, "compiler", Set.empty)
      }
      val root = exported.map(_.root).orElse(main.map(_.name))
      val all = (flowReports ++ blocks ++ builtins ++ generated).sortBy(c => (!root.contains(c.name), c.name))
      val byName = all.map(c => c.name -> c).toMap
      val requirements = required.map { name =>
        val reason = byName.get(name) match
          case None if names.contains(name)  => Some(s"'$name' is unreachable from Main")
          case None                          => Some(s"Unknown callable '$name'")
          case Some(c) if c.status == Proven => None
          case Some(c) =>
            val assumptions = if c.assumptions.isEmpty then "" else s" assuming ${c.assumptions.mkString(", ")}"
            Some(s"'$name' is ${c.status.toString.toLowerCase(java.util.Locale.ROOT)}$assumptions")
        ProofRequirement(name, reason.isEmpty, reason)
      }
      GuaranteeReport(path, all, trustedInfrastructure, diagnostics.result().distinct, requirements, exported)
    }

  private def classify(attempts: List[Attempt])(success: => GuaranteeStatus): GuaranteeStatus =
    if attempts.exists(_.outcome == PropertyOutcome.Failed) then Failed
    else if attempts.exists(_.outcome == PropertyOutcome.Inconclusive) then Inconclusive
    else success

  /** Preconditions delimit the theorem. Never present them as properties proved for arbitrary inputs. */
  private def properties(
      contract: Contract,
      checked: List[PropertyReport],
      status: GuaranteeStatus
  ): List[PropertyReport] =
    def clause(c: ContractClause, kind: PropertyKind, outcome: PropertyOutcome) =
      PropertyReport(kind, c.expression, outcome, Some(c.source), c.proof.map(_.name))

    def skipped(clauses: List[ContractClause], kind: PropertyKind) =
      clauses.filterNot(c => checked.exists(p => p.kind == kind && p.source.contains(c.source))).map { c =>
        val outcome = if status == Assumed then PropertyOutcome.Assumed else PropertyOutcome.Unchecked
        clause(c, kind, outcome)
      }

    contract.requires.map(clause(_, PropertyKind.Requires, PropertyOutcome.Required)) ++ checked ++
      skipped(contract.invariants, PropertyKind.Invariant) ++ skipped(
        contract.decreases.toList,
        PropertyKind.Decreases
      ) ++
      skipped(contract.ensures, PropertyKind.Ensures)
