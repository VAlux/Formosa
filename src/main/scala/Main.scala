import cas.{BlockStorage, CasRepository}
import http.{OpenAIApiClient, OpenAIClientConfig}
import lang.assembler.Wat2WasmBundledAssembler
import lang.compiler.{Crystalliser, LLMCompiler}
import lang.{Block, Parser, Program}

import java.nio.file.{Files, Path, Paths}
import scala.concurrent.duration.*
import scala.concurrent.{Await, ExecutionContext}

object Main:
  def main(args: Array[String]): Unit =
    if args.length != 1 then
      System.err.println("Usage: run <program.md>")
      sys.exit(1)

    given ExecutionContext = ExecutionContext.global

    val localClientConfig = OpenAIClientConfig(
      baseUrl = "http://localhost:11434/v1",
      apiKey = null,
      model = "gpt-oss:20b",
      timeoutSeconds = 3000
    )

    val casRepository = CasRepository(Paths.get(".formosa"))
    val blockStorage = BlockStorage(casRepository)
    val source = Files.readString(Path.of(args(0)))
    val program = Parser.parseProgramDef(source)
    val assembler = Wat2WasmBundledAssembler()
    val client = OpenAIApiClient(localClientConfig)
    val compiler = LLMCompiler(client)

    val crystallised = program.blocks.foldLeft(List.empty[Block]) { (acc, blockDef) =>
      println(s"Crystallising block definition: $blockDef")
      val done = Await.result(
        Crystalliser.crystallise(blockDef, compiler, assembler).map(blockStorage.storeBlock),
        localClientConfig.timeoutSeconds.seconds
      )

      println(s"✓ Crystallised: ${done.versionRef.digest}")
      acc :+ done.block
    }

    val finalProgram = Program(crystallised)
    println(s"Is coherent: ${finalProgram.coherent}")
