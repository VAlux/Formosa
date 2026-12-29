package entrypoint

import lang.backend.{BackendTestRunner, LanguageBackend, ProgramLinker}

import java.nio.file.{Path, Paths}

final class Core(
    val backend: LanguageBackend,
    val formosaBaseDir: Path = Paths.get(".formosa")
):
  val linker: ProgramLinker = backend.linker
  val testRunner: BackendTestRunner = backend.testRunner
