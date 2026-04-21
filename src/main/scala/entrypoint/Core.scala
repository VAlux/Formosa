package entrypoint

import http.CompletionClient
import lang.compiler.{CrystallizationMiddlewareChain, LLMCompiler, Linker, TokenUsageMiddleware}
import versioning.cas.{BlockStorage, CasRepository}

import java.nio.file.{Path, Paths}

final class Core(
    client: CompletionClient,
    val timeoutSeconds: Int,
    buildArtifacts: Boolean,
    val providerSelections: Map[String, String]
):
  val formosaBaseDir = Paths.get(".formosa")
  val buildDir: Option[Path] = Option.when(buildArtifacts)(formosaBaseDir.resolve("build"))

  val casRepository = CasRepository(formosaBaseDir)
  val blockStorage = BlockStorage(casRepository)
  val tokenUsageMiddleware = new TokenUsageMiddleware
  val crystallizationMiddlewares = CrystallizationMiddlewareChain(List(tokenUsageMiddleware))
  val compiler = LLMCompiler(client, crystallizationMiddlewares)
  val linker = Linker()
