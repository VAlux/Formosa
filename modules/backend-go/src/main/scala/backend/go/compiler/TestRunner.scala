package lang.compiler

import _root_.backend.go.source.GoSourceTemplateEngine
import entrypoint.Core
import lang.*
import lang.backend.BackendTestRunner
import lang.model.Block
import lang.model.flow.OrderedFlow
import lang.parser.Parser
import logging.Logger
import runtime.GoRuntimeLibrary

import scala.collection.mutable

object TestRunner extends BackendTestRunner:
  override def run(core: Core)(program: ProgramDef): Result[Unit] =
    val testedFlows = program.flows.filter(_.tests.nonEmpty)
    if testedFlows.isEmpty then
      Logger.info("test", "no pure flow tests found")
      return Right(())

    val diagnostics = collection.mutable.ListBuffer.empty[Diagnostic]

    val sourceFlowMap = program.flows.map(flow => flow.name -> flow).toMap
    val orderedFlowMap = program.orderedFlows.map(flow => flow.name -> flow).toMap
    val blockMap = program.blocks.map(block => block.name -> block).toMap
    val builtinMap = program.builtins.map(builtin => builtin.name -> builtin).toMap
    val generatedMap = program.generatedCallables.map(generated => generated.name -> generated).toMap

    testedFlows.foreach { rootFlow =>
      try
        if rootFlow.effectiveEffects.nonEmpty then
          sys.error(s"Flow '${rootFlow.name}' is effectful and cannot define tests")

        val reachableFlows = mutable.LinkedHashMap.empty[String, OrderedFlow]
        val crystallizedBlocks = mutable.LinkedHashMap.empty[String, Block]

        def loadBlock(blockName: String): Unit =
          crystallizedBlocks
            .get(blockName)
            .fold {
              val blockDef = blockMap.getOrElse(
                blockName,
                sys.error(s"Unknown block '$blockName' referenced from flow test '${rootFlow.name}'")
              )
              if blockDef.effectiveEffects.nonEmpty then
                sys.error(
                  s"Flow test '${rootFlow.name}' reached effectful block '$blockName', which is not allowed in V1"
                )
              val block =
                core.blockStorage
                  .tryLoad(blockDef, program.structs)
                  .orElse(core.stdlib.tryLoadBlock(blockDef, program.structs))
                  .getOrElse(
                    sys.error(
                      s"Flow test '${rootFlow.name}' reached fluid block '$blockName'. Implement or crystallize '$blockName' before running tests."
                    )
                  )
              crystallizedBlocks += blockName -> block
            }(_ => ())

        def visitFlow(flowName: String, includeTests: Boolean): Unit =
          if !reachableFlows.contains(flowName) then
            val sourceFlow = sourceFlowMap.getOrElse(
              flowName,
              sys.error(s"Unknown flow '$flowName' referenced from flow test '${rootFlow.name}'")
            )
            if sourceFlow.effectiveEffects.nonEmpty then
              sys.error(s"Flow test '${rootFlow.name}' reached effectful flow '$flowName', which is not allowed in V1")
            val orderedFlow = orderedFlowMap.getOrElse(flowName, sys.error(s"Missing ordered flow for '$flowName'"))
            reachableFlows += flowName -> orderedFlow
            val directCallees =
              sourceFlow.statements.flatMap(Parser.collectStmtCallees).toSet ++
                (if includeTests then sourceFlow.tests.flatMap(Parser.collectTestCallees).toSet else Set.empty[String])
            directCallees.toList.sorted.foreach { callee =>
              if orderedFlowMap.contains(callee) then visitFlow(callee, includeTests = false)
              else if blockMap.contains(callee) then loadBlock(callee)
              else if generatedMap.contains(callee) then ()
              else if builtinMap.contains(callee) then
                sys.error(
                  s"Flow test '${rootFlow.name}' reached effectful builtin '$callee', which is not allowed in V1"
                )
              else sys.error(s"Unknown callable '$callee' referenced from flow test '${rootFlow.name}'")
            }

        visitFlow(rootFlow.name, includeTests = true)

        val blockDefs = crystallizedBlocks.values.map(block => block.definition.name -> block.definition).toMap
        val orderedDeps = reachableFlows.toMap
        val typeSource = "types.go" -> GoSourceTemplateEngine.renderTypesFile(program.structs, program.enums)
        val flowSources = orderedDeps.values.toList.sortBy(_.name).map { flow =>
          s"${_root_.backend.go.FormosaGoTypeMapping.sanitizeName(flow.name)}.go" ->
            StructuredFlowGoGenerator.renderFlow(
              flow,
              blockDefs,
              Map.empty,
              orderedDeps,
              program.structs,
              generatedMap,
              checkIndexes = true
            )
        }
        val generatedSources = generatedMap.values.toList.sortBy(_.name).map { generated =>
          s"${_root_.backend.go.FormosaGoTypeMapping.sanitizeName(generated.name)}_generated.go" ->
            GoSourceTemplateEngine.renderGeneratedCallable(generated, program.structs)
        }
        val blockSources = crystallizedBlocks.values.toList.sortBy(_.definition.name).map { block =>
          s"${_root_.backend.go.FormosaGoTypeMapping.sanitizeName(block.definition.name)}.go" -> block.source
        }
        val harness = TestHarnessGenerator.renderCallableTests(
          callableName = rootFlow.name,
          tests = rootFlow.tests,
          blockDefs = blockDefs,
          builtinDefs = Map.empty,
          generatedDefs = generatedMap,
          allFlows = orderedDeps,
          structs = program.structs,
          reportFailures = true
        )

        Logger.info("test", s"running ${rootFlow.tests.size} test(s) for flow '${rootFlow.name}'")
        val result =
          GoToolchain.compileAndRun(
            typeSource :: (flowSources ++ generatedSources ++ blockSources ++ List("failure.go" -> GoRuntimeLibrary.failures, "harness.go" -> harness)),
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
