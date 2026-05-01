package entrypoint

import http.CompletionClient
import lang.backend.LanguageBackend
import lang.compiler.{CrystallizationMiddlewareChain, TokenUsageMiddleware}
import versioning.cas.{BlockStorage, CasRepository}

import java.nio.file.{Path, Paths}

final class Core(
    client: CompletionClient,
    val timeoutSeconds: Int,
    buildArtifacts: Boolean,
    val backend: LanguageBackend
):
  val formosaBaseDir = Paths.get(".formosa")
  val buildDir: Option[Path] = Option.when(buildArtifacts)(formosaBaseDir.resolve("build").resolve(backend.id.value))

  val casRepository = CasRepository(formosaBaseDir)
  val blockStorage = BlockStorage(casRepository, backend)
  val tokenUsageMiddleware = new TokenUsageMiddleware
  val crystallizationMiddlewares = CrystallizationMiddlewareChain(List(tokenUsageMiddleware))
  val compiler = backend.compiler(client, crystallizationMiddlewares)
  val linker = backend.linker
  val testRunner = backend.testRunner
  val stdlib = backend.stdlib
