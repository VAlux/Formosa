package entrypoint

import http.CompletionClient
import lang.backend.{BackendStdlib, BackendTestRunner, BlockCompiler, LanguageBackend, ProgramLinker}
import lang.compiler.{CrystallizationMiddlewareChain, TokenUsageMiddleware}
import versioning.cas.{BlockStorage, CasRepository}

import java.nio.file.{Path, Paths}

final class Core(
    client: CompletionClient,
    val timeoutSeconds: Int,
    buildArtifacts: Boolean,
    val backend: LanguageBackend,
    val verifier: Option[lang.verification.ConfiguredVerifier] = None,
    val formosaBaseDir: Path = Paths.get(".formosa")
):
  val buildDir: Option[Path] = Option.when(buildArtifacts)(formosaBaseDir.resolve("build").resolve(backend.id.value))

  private val casRepository = CasRepository(formosaBaseDir)
  private val tokenUsageMiddleware = new TokenUsageMiddleware
  val blockStorage = BlockStorage(casRepository, backend)
  val crystallizationMiddlewares = CrystallizationMiddlewareChain(List(tokenUsageMiddleware))
  val compiler: BlockCompiler = backend.compiler(client, crystallizationMiddlewares)
  def verifiedCompiler(engine: lang.verification.Verifier): BlockCompiler =
    backend.verifiedCompiler(client, crystallizationMiddlewares, engine)
  val linker: ProgramLinker = backend.linker
  val testRunner: BackendTestRunner = backend.testRunner
  val stdlib: BackendStdlib = backend.stdlib
