import http.CompletionClient
import lang.compiler.{CLinker, LLMCompiler}
import versioning.cas.{BlockStorage, CasRepository}

import java.nio.file.Paths

final class Core(client: CompletionClient, val timeoutSeconds: Int, buildArtifacts: Boolean):
  val formosaBaseDir = Paths.get(".formosa")
  val buildDir: Option[java.nio.file.Path] = Option.when(buildArtifacts)(formosaBaseDir.resolve("build"))

  val casRepository = CasRepository(formosaBaseDir)
  val blockStorage  = BlockStorage(casRepository)
  val compiler      = LLMCompiler(client)
  val cLinker       = CLinker()
