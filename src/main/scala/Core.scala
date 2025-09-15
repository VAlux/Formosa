import cas.{BlockStorage, CasRepository}
import http.{OpenAIApiClient, OpenAIClientConfig}
import lang.Parser
import lang.assembler.Wat2WasmBundledAssembler
import lang.compiler.LLMCompiler
import lang.runtime.DagExecutor

import java.nio.file.{Files, Path, Paths}

final class Core(val clientConfig: OpenAIClientConfig):
  val casRepository = CasRepository(Paths.get(".formosa"))
  val blockStorage = BlockStorage(casRepository)
  val dagExecutor = DagExecutor(blockStorage)
  val assembler = Wat2WasmBundledAssembler()
  val client = OpenAIApiClient(clientConfig)
  val compiler = LLMCompiler(client)
