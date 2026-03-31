import http.CompletionClient
import lang.assembler.Wat2WasmBundledAssembler
import lang.compiler.LLMCompiler
import lang.runtime.DagExecutor
import versioning.cas.{BlockStorage, CasRepository}
import versioning.excache.BlockExecutionCache

import java.nio.file.Paths

final class Core(client: CompletionClient, val timeoutSeconds: Int):
  private val formosaBaseDir = Paths.get(".formosa")

  val casRepository = CasRepository(formosaBaseDir)
  val blockExecutionCache = BlockExecutionCache(formosaBaseDir)
  val blockStorage = BlockStorage(casRepository)
  val dagExecutor = DagExecutor(blockStorage, blockExecutionCache)
  val assembler = Wat2WasmBundledAssembler()
  val compiler = LLMCompiler(client)
