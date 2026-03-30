import http.OpenAIClientConfig
import lang.*
import lang.compiler.Crystalliser

import java.nio.file.{Files, Path}
import scala.concurrent.duration.*
import scala.concurrent.{Await, ExecutionContext}

object Main:
  val core = Core(
    OpenAIClientConfig(
      baseUrl = "http://localhost:11434/v1",
      apiKey = null,
      model = "codellama:34b",
      timeoutSeconds = 3000
    )
  )

  private def runFile(file: String): Unit =
    given ExecutionContext = ExecutionContext.global

    val source = Files.readString(Path.of(file))
    val program = Parser.parseProgramDef(source)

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

  private def crystallize(programDef: ProgramDef): Program =
    given ExecutionContext = ExecutionContext.global

    val crystallisedBlocks = programDef.blocks.foldLeft(List.empty[Block]): (acc, blockDef) =>
      println(s"Crystallising block definition: $blockDef")
      val done = Await.result(
        Crystalliser.crystallise(blockDef, core.compiler, core.assembler).map(core.blockStorage.storeBlock),
        core.clientConfig.timeoutSeconds.seconds
      )

      println(s"✓ Crystallised: ${done.versionRef.digest}")
      acc :+ done.block

    Program(crystallisedBlocks)

  private def parseProgramDef(file: String): ProgramDef =
    val source = Files.readString(Path.of(file))
    Parser.parseProgramDef(source)

  def main(args: Array[String]): Unit =
    args match
      case Array("crystallize", file) => crystallize(parseProgramDef(file))
      case Array("run", file)         => runFile(file)
      case Array("parse", file) =>
        val program = parseProgramDef(file)
        println(s"Parsed program with ${program.blocks.length} blocks and ${program.flows.length} flows.")
        program.blocks.foreach(block => println(block.show()))
        program.flows.foreach(flow => println(flow.show()))
      case _ =>
        sys.error("Usage: run <program.md>")
        sys.exit(1)
