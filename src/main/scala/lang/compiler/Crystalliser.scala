package lang.compiler

import entrypoint.Core
import logging.Logger
import lang.*

import java.nio.file.{Files, Path}
import scala.concurrent.duration.DurationInt
import scala.concurrent.{Await, ExecutionContext, Future}

object Crystalliser:

  def crystallise(
      blockDef: BlockDef,
      compiler: Compiler,
      buildDir: Option[Path] = None,
      structs: List[StructDef] = Nil
  )(using ExecutionContext): Future[Block] =
    val signature = blockDef.inputs.map(port => s"${port.name}:${port.tpe}").mkString(", ")

    Logger.info(
      "crystallise",
      s"starting '${blockDef.name}' — [$signature]-> ${blockDef.output.tpe} (${blockDef.examples.size} example(s))"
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

  def crystallize(core: Core)(programDef: ProgramDef): Unit =
    given ExecutionContext = ExecutionContext.global

    val structs = programDef.structs
    val programTrace = ProgramTrace.from(programDef)

    val blocks = programDef.blocks
      .filter(block => programTrace.blocks.contains(block.name))
      .foldLeft(List.empty[Block])((acc, blockDef) => acc :+ crystallizeBlock(structs, blockDef)(core))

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

  private def crystallizeBlock(structs: List[StructDef], blockDef: BlockDef)(core: Core)(using ExecutionContext) =
    core.blockStorage.tryLoad(blockDef, structs) match
      case Some(cached) =>
        Logger.info("crystallise", s"'${blockDef.name}' definition unchanged - using cached version")
        cached
      case None =>
        StdlibBundle.tryLoadBlock(blockDef, structs) match
          case Some(bundled) => bundled
          case None =>
            val done = Await.result(
              Crystalliser
                .crystallise(blockDef, core.compiler, core.buildDir, structs)
                .map(b => core.blockStorage.storeBlock(b, structs)),
              core.timeoutSeconds.seconds
            )
            Logger.info("crystallise", s"stored ${done.versionRef.digest}")
            done.block
