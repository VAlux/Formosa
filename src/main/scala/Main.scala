import cats.syntax.all.*
import com.monovore.decline.*
import config.FormosaConfig
import lang.*
import lang.compiler.{Crystalliser, LinkerContext}
import lang.ImportResolver
import logging.Logger

import java.nio.file.{Files, Path, Paths}
import scala.concurrent.duration.*
import scala.concurrent.{Await, ExecutionContext}
import scala.sys.process.*

object Main:
  private var core: Core = scala.compiletime.uninitialized

  private val file = Opts.argument[Path](metavar = "program.md")

  private val parseCmd = Command("parse", "Parse a program file and print its block/flow structure") {
    file.map(printProgramDef)
  }

  private val flowArgs = Opts.arguments[String]("value").orEmpty

  private val runCmd = Command("run", "Execute the binary produced by crystallize for the MAIN flow") {
    (file, flowArgs).mapN(runFile)
  }

  private val crystallizeCmd = Command("crystallize", "Compile blocks via LLM + clang and link into a native binary") {
    file.map(p => crystallize(parseProgramDef(p)))
  }

  private val cli = Command("formosa", "GenAI-based programming language") {
    Opts.subcommand(parseCmd) orElse
      Opts.subcommand(runCmd) orElse
      Opts.subcommand(crystallizeCmd)
  }

  private def parseProgramDef(file: Path): ProgramDef =
    ImportResolver.load(file.toAbsolutePath.normalize())

  private def printProgramDef(file: Path): Unit =
    val program = parseProgramDef(file)
    Logger.info(
      "parse",
      s"${program.structs.length} struct(s), ${program.blocks.length} block(s), ${program.builtins.length} builtin(s), ${program.flows.length} flow(s)"
    )
    program.structs.foreach(s => Logger.info("parse", s"Struct: ${s.name} { ${s.fields.map(f => s"${f.name}: ${f.tpe}").mkString(", ")} }"))
    program.blocks.foreach(block => Logger.info("parse", block.show()))
    program.builtins.foreach(builtin => Logger.info("parse", builtin.show()))
    if program.flows.nonEmpty then
      program.flows.foreach(flow => Logger.info("parse", flow.show()))
      program.orderedFlows.foreach(flow => Logger.debug("parse-anf", flow.show()))
      program.normalizedFlows.foreach(flow => Logger.debug("parse-ir", flow.show()))
    else
      program.normalizedFlows.foreach(flow => Logger.info("parse", flow.show()))

  private def runFile(file: Path, args: List[String]): Unit =
    val program = parseProgramDef(file)
    program.orderedFlows
      .find(_.name.toLowerCase == "main")
      .orElse {
        sys.error("No MAIN flow found. Available flows: " + program.flows.map(_.name).mkString(", "))
        None
      }
      .foreach { _ =>
        val binaryPath = core.formosaBaseDir.resolve("build").resolve("main")
        if !Files.isExecutable(binaryPath) then sys.error(s"Binary not found at $binaryPath. Run 'crystallize' first.")
        val output = Process(Seq(binaryPath.toString) ++ args).!!
        Logger.info("run", s"output:\n$output")
      }

  private def crystallize(programDef: ProgramDef): Unit =
    given ExecutionContext = ExecutionContext.global

    val structs = programDef.structs

    val blocks = programDef.blocks.foldLeft(List.empty[Block]): (acc, blockDef) =>
      val block = core.blockStorage.tryLoad(blockDef, structs) match
        case Some(cached) =>
          Logger.info("crystallise", s"'${blockDef.name}' definition unchanged — using cached version")
          cached
        case None =>
          val done = Await.result(
            Crystalliser.crystallise(blockDef, core.compiler, core.buildDir, structs)
              .map(b => core.blockStorage.storeBlock(b, structs)),
            core.timeoutSeconds.seconds
          )
          Logger.info("crystallise", s"stored ${done.versionRef.digest}")
          done.block
      acc :+ block

    val blockSources: Map[String, String] = blocks.map(b => b.definition.name -> b.cSource).toMap
    val blockDefs: Map[String, BlockDef] = blocks.map(b => b.definition.name -> b.definition).toMap
    val builtinDefs: Map[String, BuiltinDef] = programDef.builtins.map(b => b.name -> b).toMap
    val binaryDir = core.formosaBaseDir.resolve("build")

    val mainFlow = programDef.orderedFlows
      .find(_.name.equalsIgnoreCase("Main"))
      .getOrElse(sys.error("No MAIN flow found — add a '### Flow: Main(...)' section"))

    val subFlows = programDef.orderedFlows
      .filterNot(_.name.equalsIgnoreCase("Main"))
      .map(f => f.name -> f)
      .toMap


    Logger.info("link", s"linking ${subFlows.size} sub-flow(s) + Main (${OrderedFlow.getCalleeNames(mainFlow).size} direct callee(s))")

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
    
    val result = core.cLinker.link(context)
    if result.succeeded then Logger.info("link", s"✓ binary ready → ${binaryDir.resolve("main")}")
    else sys.error(s"Linking failed:\n${result.stderr}\n${result.stdout}")

  def main(args: Array[String]): Unit =
    val settings = FormosaConfig.load(Paths.get(".formosa"))
    Logger.setLevel(settings.logLevel)
    core = Core(settings.client, settings.timeoutSeconds, settings.buildArtifacts, settings.providerSelections)
    cli.parse(args.toList, sys.env) match
      case Right(action) => action
      case Left(help) =>
        Logger.error("main", help.show)
        sys.exit(if help.errors.isEmpty then 0 else 1)
