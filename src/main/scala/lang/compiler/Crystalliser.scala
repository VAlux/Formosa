package lang.compiler

import entrypoint.Core
import lang.*
import logging.Logger

import java.nio.file.{Files, Path}
import scala.concurrent.duration.DurationInt
import scala.concurrent.{Await, ExecutionContext, Future}

object Crystalliser:

  def crystallize(core: Core)(programDef: ProgramDef): CrystallizationRunReport =
    given ExecutionContext = ExecutionContext.global

    val structs = programDef.structs
    val programTrace = ProgramTrace.from(programDef)
    val reachableBlocks = programDef.blocks.filter(block => programTrace.blocks.contains(block.name))

    core.crystallizationMiddlewares.onRunStarted(reachableBlocks)

    try
      val blocks = reachableBlocks.foldLeft(List.empty[Block])((acc, blockDef) => acc :+ crystallizeBlock(structs, blockDef)(core))

      val blockSources: Map[String, String] = blocks.map(block => block.definition.name -> block.cSource).toMap
      val blockDefs: Map[String, BlockDef] = blocks.map(block => block.definition.name -> block.definition).toMap
      val builtinDefs: Map[String, BuiltinDef] = programTrace.builtins
      val binaryDir = core.formosaBaseDir.resolve("build")

      val mainFlow = programDef.orderedFlows
        .find(_.name.equalsIgnoreCase("Main"))
        .getOrElse(sys.error("No MAIN flow found — add a '### Flow: Main(...)' section"))

      val subFlows = programTrace.flows

      Logger.info(
        "link",
        s"linking ${subFlows.size} sub-flow(s) + Main (${OrderedFlow.getCalleeNames(mainFlow).size} direct callee(s))"
      )

      val context = LinkerContext(
        flow = mainFlow,
        blockDefs = blockDefs,
        builtinDefs = builtinDefs,
        blockSources = blockSources,
        allFlows = subFlows,
        providerSelections = core.providerSelections,
        structs = structs,
        outputDir = binaryDir,
        binaryName = "main"
      )

      val result = core.linker.link(context)
      if result.success then Logger.info("link", s"✓ binary ready → ${binaryDir.resolve("main")}")
      else sys.error(s"Linking failed:\n${result.stderr}\n${result.stdout}")

      val report = core.crystallizationMiddlewares.runReport.getOrElse(CrystallizationRunReport.Empty)
      logRunSummary(report)
      report
    finally
      core.crystallizationMiddlewares.onRunFinished()

  private def crystallizeBlock(structs: List[StructDef], blockDef: BlockDef)(core: Core)(using ExecutionContext): Block =
    core.blockStorage.tryLoad(blockDef, structs) match
      case Some(cached) =>
        core.crystallizationMiddlewares.onBlockFinished(blockDef, CrystallizationBlockOrigin.CacheHit)
        Logger.info("crystallise", s"'${blockDef.name}' definition unchanged - using cached version")
        cached
      case None =>
        StdlibBundle.tryLoadBlock(blockDef, structs) match
          case Some(bundled) =>
            core.crystallizationMiddlewares.onBlockFinished(blockDef, CrystallizationBlockOrigin.Bundled)
            bundled
          case None =>
            core.crystallizationMiddlewares.onBlockStarted(blockDef)
            try
              val stored = Crystalliser
                .crystallise(blockDef, core.compiler, core.buildDir, structs)
                .map { block =>
                  val report = core.crystallizationMiddlewares.blockReport(blockDef.name)
                  core.blockStorage.storeBlock(block, structs, report)
                }
              val done = Await.result(stored, core.timeoutSeconds.seconds)
              core.crystallizationMiddlewares.onBlockFinished(blockDef, CrystallizationBlockOrigin.Generated)
              Logger.info("crystallise", s"stored ${done.versionRef.digest}")
              done.block
            catch
              case error: Throwable =>
                core.crystallizationMiddlewares.onBlockFailed(blockDef, error)
                throw error

  def crystallise(
      blockDef: BlockDef,
      compiler: Compiler,
      buildDir: Option[Path] = None,
      structs: List[StructDef] = Nil
  )(using ExecutionContext): Future[Block] =
    val signature = blockDef.inputs.map(port => s"${port.name}:${port.tpe}").mkString(", ")

    Logger.info(
      "crystallise",
      s"starting '${blockDef.name}' — [$signature]-> ${blockDef.output.tpe} (${blockDef.tests.size} test(s))"
    )

    compiler
      .generate(blockDef, structs, buildDir)
      .map: cSource =>
        buildDir.foreach: dir =>
          Files.createDirectories(dir)
          val artifact = dir.resolve(s"${blockDef.name}.c")
          Files.writeString(artifact, cSource)
          Logger.debug("crystallise", s"artifact written ->  $artifact")

        Logger.info("crystallise", s"'${blockDef.name}' crystallized (${cSource.linesIterator.length} lines of C)")
        Block(blockDef.copy(state = BlockState.Crystallized), cSource = cSource)

  private def logRunSummary(report: CrystallizationRunReport): Unit =
    if report.blocks.nonEmpty then
      report.blocks.foreach { block =>
        Logger.info(
          "tokens",
          s"block '${block.blockName}' [${block.origin.render}] attempts=${block.attempts} " +
            s"input=${block.usage.inputTokens} output=${block.usage.outputTokens} " +
            s"reasoning=${block.usage.reasoningTokens} total=${block.usage.totalTokens}"
        )
      }

      Logger.info(
        "tokens",
        s"run totals: generated=${report.generatedCount}, cached=${report.cachedCount}, bundled=${report.bundledCount}, " +
          s"input=${report.totals.inputTokens}, output=${report.totals.outputTokens}, " +
          s"reasoning=${report.totals.reasoningTokens}, total=${report.totals.totalTokens}"
      )
