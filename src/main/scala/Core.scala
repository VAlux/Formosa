import http.{OpenAIApiClient, OpenAIClientConfig}
import lang.assembler.Wat2WasmBundledAssembler
import lang.compiler.LLMCompiler
import lang.runtime.DagExecutor
import versioning.cas.{BlockStorage, CasRepository}

import java.nio.file.Paths

final class Core(val clientConfig: OpenAIClientConfig):
  val casRepository = CasRepository(Paths.get(".formosa"))
  val blockStorage = BlockStorage(casRepository)
  val dagExecutor = DagExecutor(blockStorage)
  val assembler = Wat2WasmBundledAssembler()
  val client = OpenAIApiClient(clientConfig)
  val compiler = LLMCompiler(client)
