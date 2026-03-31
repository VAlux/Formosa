import com.monovore.decline.*
import config.FormosaConfig
import lang.*
import lang.compiler.Crystalliser

import java.nio.file.{Files, Path, Paths}
import scala.concurrent.duration.*
import scala.concurrent.{Await, ExecutionContext}

object Main:
  private var core: Core = scala.compiletime.uninitialized

  private val file = Opts.argument[Path](metavar = "program.md")

  private val parseCmd = Command("parse", "Parse a program file and print its block/flow structure") {
    file.map(printProgramDef)
  }

  private val runCmd = Command("run", "Execute the MAIN flow of a program") {
    file.map(runFile)
  }

  private val crystallizeCmd = Command("crystallize", "Compile blocks via LLM + assembler and persist to CAS") {
    file.map(p => crystallize(parseProgramDef(p)))
  }

  private val cli = Command("formosa", "GenAI-based programming language") {
    Opts.subcommand(parseCmd) orElse
      Opts.subcommand(runCmd) orElse
      Opts.subcommand(crystallizeCmd)
  }

  private def parseProgramDef(file: Path): ProgramDef =
    val source = Files.readString(file)
    Parser.parseProgramDef(source)

  private def printProgramDef(file: Path): Unit =
    val program = parseProgramDef(file)
    println(s"Parsed program with ${program.blocks.length} blocks and ${program.flows.length} flows.")
    program.blocks.foreach(block => println(block.show()))
    program.flows.foreach(flow => println(flow.show()))

  private def runFile(file: Path): Unit =
    given ExecutionContext = ExecutionContext.global

    val program = parseProgramDef(file)
    program.flows
      .find(_.name.toLowerCase() == "main")
      .orElse({
        sys.error("No MAIN flow found. Available flows: " + program.flows.map(_.name).mkString(", "))
        None
      })
      .foreach(mainFlow => {
        println(s"Executing MAIN flow:")
        val flowResult = core.dagExecutor.runFlow(program, flow = mainFlow, flowInputs = Map("a" -> 10, "b" -> 20))
        println(s"Flow result: $flowResult")
      })

  private def crystallize(programDef: ProgramDef): Unit =
    given ExecutionContext = ExecutionContext.global

    programDef.blocks.foldLeft(List.empty[Block]): (acc, blockDef) =>
      println(s"Crystallising block definition: $blockDef")
      val done = Await.result(
        Crystalliser.crystallise(blockDef, core.compiler, core.assembler).map(core.blockStorage.storeBlock),
        core.timeoutSeconds.seconds
      )
      println(s"✓ Crystallised: ${done.versionRef.digest}")
      acc :+ done.block

  def main(args: Array[String]): Unit =
    val settings = FormosaConfig.load(Paths.get(".formosa"))
    core = Core(settings.client, settings.timeoutSeconds)
    cli.parse(args.toList, sys.env) match
      case Right(action) => action
      case Left(help) =>
        System.err.println(help)
        sys.exit(if help.errors.isEmpty then 0 else 1)
