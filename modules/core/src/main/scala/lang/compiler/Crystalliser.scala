package lang.compiler

import entrypoint.Core
import lang.*
import lang.backend.GeneratedArtifact
import lang.model.flow.Flow.StructDef
import lang.model.flow.OrderedFlow
import lang.model.{AssetPaths, Block, BlockDef, BlockKind, BlockState, BuiltinDef}
import logging.Logger
import versioning.cas.ProofContext

import java.nio.file.{Files, Path}
import scala.concurrent.duration.DurationInt
import scala.concurrent.{Await, ExecutionContext, Future}

object Crystalliser:
  /** Links a program. With `generate` off, a block without a stored implementation is an error and no model is called. */
  def crystallize(core: Core, generate: Boolean = true)(programDef: ProgramDef): Result[CrystallizationRunReport] =
    given ExecutionContext = ExecutionContext.global

    val structs = programDef.structs
    ProgramTrace.from(programDef).flatMap { programTrace =>
      val reachableBlocks = programDef.blocks.filter(block => programTrace.blocks.contains(block.name))
      core.crystallizationMiddlewares.onRunStarted(reachableBlocks)

      try
        val proofContext = core.verifier.map(new ProofContext(_))
        val blockResults = reachableBlocks.map { block =>
          val proof = proofContext.filter(_ => block.contract.clauses.nonEmpty)
          crystallizeBlock(structs, block, programDef.sources, proof, generate)(core)
        }
        Result.sequence(blockResults).flatMap { blocks =>
          val blockArtifacts: Map[String, GeneratedArtifact] = blocks.map(block => block.definition.name -> block.artifact).toMap
          val blockDefs: Map[String, BlockDef] = blocks.map(block => block.definition.name -> block.definition).toMap
          val builtinDefs: Map[String, BuiltinDef] = programTrace.builtins
          val binaryDir = core.formosaBaseDir.resolve("build").resolve(core.backend.id.value)

          val mainFlow = programDef.orderedFlows.find(_.name.equalsIgnoreCase("Main")).get
          val subFlows = programTrace.flows

          Logger.info(
            "link",
            s"linking ${subFlows.size} sub-flow(s) + Main (${OrderedFlow.getCalleeNames(mainFlow).size} direct callee(s))"
          )

          val context = LinkerContext(
            flow = mainFlow,
            blockDefs = blockDefs,
            builtinDefs = builtinDefs,
            generatedDefs = programDef.generatedCallables.map(generated => generated.name -> generated).toMap,
            blockArtifacts = blockArtifacts,
            allFlows = subFlows,
            structs = structs,
            outputDir = binaryDir,
            artifactName = "main",
            sources = programDef.sources,
            enums = programDef.enums
          )

          core.linker.link(context).map { result =>
            if result.success then Logger.info("link", s"✓ artifact ready → ${binaryDir.resolve("main")}")
            val report = core.crystallizationMiddlewares.runReport.getOrElse(CrystallizationRunReport.Empty)
            logRunSummary(report)
            report
          }
        }
      finally core.crystallizationMiddlewares.onRunFinished()
    }

  private def crystallizeBlock(
      structs: List[StructDef],
      blockDef: BlockDef,
      sources: ProgramSources,
      proof: Option[ProofContext],
      generate: Boolean
  )(core: Core)(using ExecutionContext): Result[Block] =
    blockDef.kind match
      case BlockKind.StaticAsset(contentType, outputPath, content) =>
        val relativePath = AssetPaths.relativePath(blockDef.name, contentType, outputPath)
        val artifact = GeneratedArtifact.single(core.backend.id, relativePath, content)
        core.crystallizationMiddlewares.onBlockStarted(blockDef)
        core.crystallizationMiddlewares.onBlockFinished(blockDef, CrystallizationBlockOrigin.Bundled)
        Logger.info("crystallise", s"'${blockDef.name}' is a static asset - using literal body")
        Right(Block(blockDef.copy(state = BlockState.Crystallized), artifact))
      case _ =>
        crystallizeFluidBlock(structs, blockDef, sources, proof, generate)(core)

  private def crystallizeFluidBlock(
      structs: List[StructDef],
      blockDef: BlockDef,
      sources: ProgramSources,
      proof: Option[ProofContext],
      generate: Boolean
  )(core: Core)(using ExecutionContext): Result[Block] =
    val bundled = if proof.isDefined then None else core.stdlib.tryLoadBlock(blockDef, structs)
    bundled match
      case Some(block) =>
        Logger.info("stdlib", s"using bundled ${core.backend.id.value} artifact for '${blockDef.name}'")
        core.crystallizationMiddlewares.onBlockFinished(blockDef, CrystallizationBlockOrigin.Bundled)
        Right(block)
      case None =>
        val cached = proof match
          case Some(context) => core.blockStorage.tryLoadVerified(blockDef, structs, context)
          case None          => core.blockStorage.tryLoad(blockDef, structs)
        cached match
          case Some(cached) =>
            core.crystallizationMiddlewares.onBlockFinished(blockDef, CrystallizationBlockOrigin.CacheHit)
            Logger.info("crystallise", s"'${blockDef.name}' definition unchanged - using cached version")
            Right(cached)
          case None if !generate =>
            Left(
              DiagnosticReport.one(
                Diagnostic(
                  DiagnosticDomain.compiling,
                  s"Block '${blockDef.name}' has no stored implementation. Supply one with 'formosa implement' or " +
                    "generate it with 'formosa crystallize'",
                  sources.blocks.get(blockDef.name)
                )
              )
            )
          case None =>
            core.crystallizationMiddlewares.onBlockStarted(blockDef)
            try
              val compiler = proof.fold(core.compiler)(p => core.verifiedCompiler(p.verifier))
              val generated = crystallise(blockDef, compiler, core.buildDir, structs)
              val done = Await.result(generated, core.timeoutSeconds.seconds).map { block =>
                val report = core.crystallizationMiddlewares.blockReport(blockDef.name)
                core.blockStorage.storeBlock(block, structs, report, proof)
              }
              core.crystallizationMiddlewares.onBlockFinished(blockDef, CrystallizationBlockOrigin.Generated)
              done match
                case Left(report) =>
                  core.crystallizationMiddlewares.onBlockFailed(
                    blockDef,
                    RuntimeException(report.diagnostics.map(_.message).mkString("; "))
                  )
                  Left(
                    DiagnosticReport
                      .fromSeq(
                        report.diagnostics.map { diagnostic =>
                          diagnostic.copy(source = diagnostic.source.orElse(sources.blocks.get(blockDef.name)))
                        }
                      )
                      .get
                  )
                case Right(result) =>
                  Logger.info("crystallise", s"stored ${result.versionRef.digest}")
                  Right(result.block)
            catch
              case error: Throwable =>
                core.crystallizationMiddlewares.onBlockFailed(blockDef, error)
                Left(
                  DiagnosticReport.one(
                    Diagnostic(
                      DiagnosticDomain.compiling,
                      Option(error.getMessage).getOrElse(s"Failed to crystallize '${blockDef.name}'"),
                      sources.blocks.get(blockDef.name)
                    )
                  )
                )

  def crystallise(
      blockDef: BlockDef,
      compiler: lang.backend.BlockCompiler,
      buildDir: Option[Path] = None,
      structs: List[StructDef] = Nil
  )(using ExecutionContext): Future[Result[Block]] =
    val signature = blockDef.inputs.map(port => s"${port.name}:${port.tpe}").mkString(", ")

    Logger.info(
      "crystallise",
      s"starting '${blockDef.name}' [$signature] -> ${blockDef.output.tpe} (${blockDef.tests.size} test(s))"
    )

    compiler
      .generate(blockDef, structs, buildDir)
      .map {
        case Left(report) => Left(report)
        case Right(artifact) =>
          buildDir.foreach { dir =>
            Files.createDirectories(dir)
            artifact.files.foreach { file =>
              val artifactPath = dir.resolve(file.path)
              Option(artifactPath.getParent).foreach(Files.createDirectories(_))
              Files.writeString(artifactPath, file.content)
              Logger.debug("crystallise", s"artifact written -> $artifactPath")
            }
          }

          Logger.info("crystallise", s"'${blockDef.name}' crystallized (${artifact.primaryContent.linesIterator.length} lines)")
          Right(Block(blockDef.copy(state = BlockState.Crystallized), artifact))
      }

  private def logRunSummary(report: CrystallizationRunReport): Unit =
    report.blocks.foreach { block =>
      Logger.info(
        "usage",
        "block '%s' [%s], attempts=%d, input=%d, output=%d, reasoning=%d, total=%d, "
          .format(
            block.blockName,
            block.origin.render,
            block.attempts,
            block.usage.inputTokens,
            block.usage.outputTokens,
            block.usage.reasoningTokens,
            block.usage.totalTokens
          )
      )
    }

    Logger.info(
      "usage",
      "run totals: generated=%d, cached=%d, bundled=%d, input=%d, output=%d, reasoning=%d,  total=%d"
        .format(
          report.generatedCount,
          report.cachedCount,
          report.bundledCount,
          report.totals.inputTokens,
          report.totals.outputTokens,
          report.totals.reasoningTokens,
          report.totals.totalTokens
        )
    )
