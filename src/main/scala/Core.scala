import http.{OpenAIApiClient, OpenAIClientConfig}
import lang.assembler.Wat2WasmBundledAssembler
import lang.compiler.LLMCompiler
import lang.runtime.DagExecutor
import versioning.cas.{BlockStorage, CasRepository}
import versioning.excache.BlockExecutionCache

import java.nio.file.Paths

final class Core(val clientConfig: OpenAIClientConfig):
  private val formosaBaseDir = Paths.get(".formosa")

  val casRepository = CasRepository(formosaBaseDir)
  val blockExecutionCache = BlockExecutionCache(formosaBaseDir)
  val blockStorage = BlockStorage(casRepository)
  val dagExecutor = DagExecutor(blockStorage, blockExecutionCache)
  val assembler = Wat2WasmBundledAssembler()
  val client = OpenAIApiClient(clientConfig)
  val compiler = LLMCompiler(client)
