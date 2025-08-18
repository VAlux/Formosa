import http.{OpenAIApiClient, OpenAIClientConfig}
import lang.assembler.Wat2WasmBundledAssembler
import lang.compiler.{Crystalliser, LLMCompiler}
import lang.{BlockDef, Parser, Program}

import java.nio.file.{Files, Path}
import scala.concurrent.duration.*
import scala.concurrent.{Await, ExecutionContext}

object Main:
  def main(args: Array[String]): Unit =
    if args.length != 1 then
      System.err.println("Usage: run <program.md>")
      sys.exit(1)

    given ExecutionContext = ExecutionContext.global

    val src = Files.readString(Path.of(args(0)))

    val prog = Parser.parseProgram(src)

    val asm = Wat2WasmBundledAssembler()
//    val compiler = StubCompiler // swap with real compiler

    val localConfig = OpenAIClientConfig(
      baseUrl = "http://localhost:11434/v1",
      apiKey = null,
      model = "gpt-oss:20b",
      timeoutSeconds = 3000
    )

    val client = OpenAIApiClient(localConfig)
    val compiler = LLMCompiler(client)

    val crystallised = prog.blocks.foldLeft(List.empty[BlockDef]) { (acc, block) =>
      println(s"Crystallising block: $block")
      val done = Await.result(Crystalliser.crystallise(block, compiler, asm), localConfig.timeoutSeconds.seconds)
      println(s"✓ Crystallised: ${done.name}")
      acc :+ done
    }

    val finalProgram = Program(crystallised)
    println(s"Is coherent: ${finalProgram.coherent}")
