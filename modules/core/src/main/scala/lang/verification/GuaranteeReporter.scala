package lang.verification

import lang.*
import lang.model.AssetReferences
import lang.model.flow.OrderedFlow
import lang.verification.GuaranteeStatus.*
import lang.verification.ProgramVerifier.{Attempt, Session}

object GuaranteeReporter:
  def collect(
      program: ProgramDef,
      path: String,
      verifier: Verifier,
      required: List[String] = Nil,
      trustedInfrastructure: List[String] = Nil,
      library: Boolean = false,
      exported: Option[lang.backend.ExportIdentity] = None
  ): Result[GuaranteeReport] =
    val names = program.flows.map(_.name) ++ program.staticAssets.map(_.name) ++
      program.builtins.map(_.name) ++ program.generatedCallables.map(_.name)
    if names.distinct.size != names.size then
      return Result.failure(DiagnosticDomain.verification, "Verification requires unambiguous callable names")

    val replaced = exported.flatMap(_.replaced)
    val missing = "Hand-written replacement has no matching implementation proof"
    def testsFor(names: List[String]) =
      TestEvidence(names, Option.when(exported.nonEmpty && names.nonEmpty)(EvidenceState.Matching))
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

      val staticAssets = program.staticAssets.filter(b => trace.staticAssets.contains(b.name)).map { asset =>
        val name = asset.name
        val deps = AssetReferences.extract(asset.body.content).filter(trace.staticAssets.contains)
        CallableReport(name, "staticAsset", asset.inputs, asset.output, program.sources.callable(name),
          Nil, deps.sorted, "source", Unchecked, Nil, Nil, None, testsFor(Nil))
      }

      val flowReports = flows.map { flow =>
        val attempt = checks(flow.name)
        val remaining = attempt.assumptions.toList.sorted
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

      def trusted(name: String, kind: String, inputs: List[Port], output: Port, origin: String, effects: Set[String],
          dependencies: List[String] = Nil) =
        CallableReport(
          name,
          kind,
          inputs,
          output,
          program.sources.callable(name),
          effects.toList.sorted,
          dependencies,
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
        trusted(g.name, "generated", g.inputs, g.output, "compiler", Set.empty,
          AssetReferences.extract(g).sorted)
      }
      val root = exported.map(_.root).orElse(main.map(_.name))
      val all = (flowReports ++ staticAssets ++ builtins ++ generated).sortBy(c => (!root.contains(c.name), c.name))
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
