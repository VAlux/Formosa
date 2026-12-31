package lang.compiler

import _root_.backend.go.source.GoSourceTemplateEngine
import entrypoint.Core
import lang.*
import lang.backend.BackendTestRunner
import lang.model.flow.OrderedFlow
import lang.parser.Parser
import logging.Logger
import runtime.GoRuntimeLibrary

import scala.collection.mutable

object TestRunner extends BackendTestRunner:
  override def run(core: Core)(program: ProgramDef): Result[Unit] =
    // Imported foundation flows are shared with every application. Check their own examples in the stdlib suite.
    val testedFlows = (program.flows ++ program.genericTests).filter { flow =>
      flow.tests.nonEmpty && !program.sources.flows.get(flow.name).exists(ref => StdlibBundle.isStdImport(ref.path))
    }
    if testedFlows.isEmpty then
      Logger.info("test", "no pure flow tests found")
      return Right(())

    val diagnostics = collection.mutable.ListBuffer.empty[Diagnostic]

    val sourceFlowMap = (program.genericTests ++ program.flows).map(flow => flow.name -> flow).toMap
    val orderedFlowMap = program.orderedFlows.map(flow => flow.name -> flow).toMap
    val assets = program.staticAssets.map(asset => asset.name -> asset).toMap
    val builtinMap = program.builtins.map(builtin => builtin.name -> builtin).toMap
    val generatedMap = program.generatedCallables.map(generated => generated.name -> generated).toMap

    testedFlows.foreach { rootFlow =>
      try
        if rootFlow.effectiveEffects.nonEmpty then
          sys.error(s"Flow '${rootFlow.name}' is effectful and cannot define tests")

        val reachableFlows = mutable.LinkedHashMap.empty[String, OrderedFlow]
        val requiredBuiltins = mutable.Set.empty[String]

        def visitFlow(flowName: String, includeTests: Boolean): Unit =
          if !reachableFlows.contains(flowName) then
            val sourceFlow = sourceFlowMap.getOrElse(
              flowName,
              sys.error(s"Unknown flow '$flowName' referenced from flow test '${rootFlow.name}'")
            )
            if sourceFlow.effectiveEffects.nonEmpty then
              sys.error(s"Flow test '${rootFlow.name}' reached effectful flow '$flowName'")
            // A generic flow has no body of its own. Its tests call the copies that they need.
            if !program.genericTests.contains(sourceFlow) then
              reachableFlows += flowName ->
                orderedFlowMap.getOrElse(flowName, sys.error(s"Missing ordered flow for '$flowName'"))
            val directCallees =
              sourceFlow.statements.flatMap(Parser.collectStmtCallees).toSet ++
                (if includeTests then sourceFlow.tests.flatMap(Parser.collectTestCallees).toSet else Set.empty[String])
            directCallees.toList.sorted.foreach { callee =>
              if orderedFlowMap.contains(callee) then visitFlow(callee, includeTests = false)
              else if assets.contains(callee) || generatedMap.contains(callee) then ()
              else if builtinMap.contains(callee) then
                if builtinMap(callee).effectiveEffects.nonEmpty then
                  sys.error(s"Flow test '${rootFlow.name}' reached effectful builtin '$callee'")
                requiredBuiltins += callee
              else sys.error(s"Unknown callable '$callee' referenced from flow test '${rootFlow.name}'")
            }

        visitFlow(rootFlow.name, includeTests = true)

        val builtins = builtinMap.view.filterKeys(requiredBuiltins).toMap
        val orderedDeps = reachableFlows.toMap
        val typeSource = "types.go" -> GoSourceTemplateEngine.renderTypesFile(program.structs, program.enums)
        val flowSources = orderedDeps.values.toList.sortBy(_.name).map { flow =>
          // Go ignores files that end in _test.go or in the name of another platform.
          s"${_root_.backend.go.FormosaGoTypeMapping.sanitizeName(flow.name)}_flow.go" ->
            StructuredFlowGoGenerator.renderFlow(
              flow,
              assets,
              builtins,
              orderedDeps,
              program.structs,
              generatedMap,
              checkIndexes = true
            )
        }
        val assetSources = GoSourceTemplateEngine.renderStaticAssets(program.staticAssets)
        val generatedSources = generatedMap.values.toList.sortBy(_.name).map { generated =>
          s"${_root_.backend.go.FormosaGoTypeMapping.sanitizeName(generated.name)}_generated.go" ->
            GoSourceTemplateEngine.renderGeneratedCallable(generated, program.structs)
        }
        val runtime = GoRuntimeLibrary.render(builtins.values).map("runtime.go" -> _)
        val sorting = Option.when(FlowGoSourceGenerator.sorts(orderedDeps.values.toList ++ rootFlow.tests)):
          "sort.go" -> GoRuntimeLibrary.sorting()
        val harness = TestHarnessGenerator.renderCallableTests(
          callableName = rootFlow.name,
          tests = rootFlow.tests,
          assets = assets,
          builtinDefs = builtins,
          generatedDefs = generatedMap,
          allFlows = orderedDeps,
          structs = program.structs,
          reportFailures = true
        )

        Logger.info("test", s"running ${rootFlow.tests.size} test(s) for flow '${rootFlow.name}'")
        val result =
          GoToolchain.compileAndRun(
            typeSource :: (flowSources ++ assetSources ++ generatedSources ++ runtime ++ sorting ++
              List("failure.go" -> GoRuntimeLibrary.failures, "harness.go" -> harness)),
            GoToolchain.DefaultGoPath
          )
        if !result.success then
          diagnostics += Diagnostic(
            DiagnosticDomain.testing,
            s"Flow tests failed for '${rootFlow.name}'",
            program.sources.flows.get(rootFlow.name),
            Vector(
              DiagnosticDetail("stdout", result.stdout),
              DiagnosticDetail("stderr", result.stderr)
            ).filter(detail => detail.content.nonEmpty)
          )
        else Logger.info("test", s"✓ flow '${rootFlow.name}' tests passed")
      catch
        case error: RuntimeException =>
          diagnostics += Diagnostic(
            DiagnosticDomain.testing,
            error.getMessage,
            program.sources.flows.get(rootFlow.name)
          )
    }

    Result.fromDiagnostics(diagnostics.toList, ())
