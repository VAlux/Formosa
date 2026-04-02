import cats.syntax.all.*
import com.monovore.decline.*
import config.FormosaConfig
import lang.*
import lang.compiler.Crystalliser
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
    Parser.parseProgramDef(Files.readString(file))

  private def printProgramDef(file: Path): Unit =
    val program = parseProgramDef(file)
    Logger.info("parse", s"${program.blocks.length} block(s), ${program.flows.length} flow(s)")
    program.blocks.foreach(block => Logger.info("parse", block.show()))
    program.flows.foreach(flow => Logger.info("parse", flow.show()))

  private def runFile(file: Path, args: List[String]): Unit =
    val program = parseProgramDef(file)
    program.flows
      .find(_.name.toLowerCase == "main")
      .orElse {
        sys.error("No MAIN flow found. Available flows: " + program.flows.map(_.name).mkString(", "))
        None
      }
      .foreach { _ =>
        val binaryPath = core.formosaBaseDir.resolve("build").resolve("main")
        if !Files.isExecutable(binaryPath) then
          sys.error(s"Binary not found at $binaryPath. Run 'crystallize' first.")
        val output = Process(Seq(binaryPath.toString) ++ args).!!
        Logger.info("run", s"output:\n$output")
      }

  private def crystallize(programDef: ProgramDef): Unit =
    given ExecutionContext = ExecutionContext.global

    val blocks = programDef.blocks.foldLeft(List.empty[Block]): (acc, blockDef) =>
      val done = Await.result(
        Crystalliser.crystallise(blockDef, core.compiler, core.buildDir).map(core.blockStorage.storeBlock),
        core.timeoutSeconds.seconds
      )
      Logger.info("crystallise", s"stored ${done.versionRef.digest}")
      acc :+ done.block

    val blockSources: Map[String, String] = blocks.map(b => b.definition.name -> b.cSource).toMap
    val blockDefs: Map[String, BlockDef]  = blocks.map(b => b.definition.name -> b.definition).toMap
    val binaryDir = core.formosaBaseDir.resolve("build")

    programDef.flows.foreach { flow =>
      Logger.info("link", s"linking flow '${flow.name}' (${Flow.getBlockNames(flow).size} block(s))")
      val binaryName = flow.name.toLowerCase
      val result = core.cLinker.link(
        flow         = flow,
        blockDefs    = blockDefs,
        blockSources = blockSources,
        outputDir    = binaryDir,
        binaryName   = binaryName
      )
      if result.succeeded then
        Logger.info("link", s"✓ binary ready → ${binaryDir.resolve(binaryName)}")
      else
        sys.error(s"Linking flow '${flow.name}' failed:\n${result.stderr}\n${result.stdout}")
    }

  def main(args: Array[String]): Unit =
    val settings = FormosaConfig.load(Paths.get(".formosa"))
    Logger.setLevel(settings.logLevel)
    core = Core(settings.client, settings.timeoutSeconds, settings.buildArtifacts)
    cli.parse(args.toList, sys.env) match
      case Right(action) => action
      case Left(help) =>
        System.err.println(help)
        sys.exit(if help.errors.isEmpty then 0 else 1)
