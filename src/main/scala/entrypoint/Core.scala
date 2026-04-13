package entrypoint

import http.CompletionClient
import lang.compiler.{LLMCompiler, Linker}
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
  val compiler = LLMCompiler(client)
  val linker = Linker()
