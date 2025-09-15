import http.OpenAIClientConfig
import lang.compiler.Crystalliser
import lang.{Block, Parser, Program, ProgramDef}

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

  private def runFile(file: String): Unit = {
    given ExecutionContext = ExecutionContext.global

    val source = Files.readString(Path.of(file))
    val program = Parser.parseProgramDef(source)

    program.flows
      .find(_.name.toLowerCase() == "main")
      .foreach(mainFlow => {
        println(s"Executing MAIN flow:")
        core.dagExecutor.runFlow(program, flow = mainFlow, flowInputs = Map("a" -> 10, "b" -> 20))
      })
  }

  private def cristallize(programDef: ProgramDef): Program = {
    given ExecutionContext = ExecutionContext.global

    val crystallisedBlocks = programDef.blocks.foldLeft(List.empty[Block]) { (acc, blockDef) =>
      println(s"Crystallising block definition: $blockDef")
      val done = Await.result(
        Crystalliser.crystallise(blockDef, core.compiler, core.assembler).map(core.blockStorage.storeBlock),
        core.clientConfig.timeoutSeconds.seconds
      )

      println(s"✓ Crystallised: ${done.versionRef.digest}")
      acc :+ done.block
    }

    Program(crystallisedBlocks)
  }

  private def parseProgramDef(file: String): ProgramDef =
    val source = Files.readString(Path.of(file))
    Parser.parseProgramDef(source)

  def main(args: Array[String]): Unit =
    args match
      case Array("cristallize", file) => cristallize(parseProgramDef(file))
      case Array("execute", file)     => runFile(file)
      case Array("parse", file) =>
        val program = parseProgramDef(file)
        println(s"Parsed program with ${program.blocks.length} blocks and ${program.flows.length} flows.")
        program.blocks.foreach(block => println(block.show()))
        program.flows.foreach(flow => println(flow.show()))
      case _ =>
        System.err.println("Usage: run <program.md>")
        sys.exit(1)
