import http.CompletionClient
import lang.compiler.{Linker, LLMCompiler}
import versioning.cas.{BlockStorage, CasRepository}

import java.nio.file.Paths

final class Core(client: CompletionClient, val timeoutSeconds: Int, buildArtifacts: Boolean, val providerSelections: Map[String, String]):
  val formosaBaseDir = Paths.get(".formosa")
  val buildDir: Option[java.nio.file.Path] = Option.when(buildArtifacts)(formosaBaseDir.resolve("build"))

  val casRepository = CasRepository(formosaBaseDir)
  val blockStorage  = BlockStorage(casRepository)
  val compiler      = LLMCompiler(client)
  val cLinker       = Linker()
