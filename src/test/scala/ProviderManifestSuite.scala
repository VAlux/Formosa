import runtime.ProviderManifest

import java.nio.file.Files

class ProviderManifestSuite extends munit.FunSuite:

  test("loads the time provider manifest"):
    val manifest = ProviderManifest.load("time", "posix")
    assertEquals(manifest.family, "time")
    assertEquals(manifest.implementation, "posix")
    assertEquals(manifest.builtins.map(_.name), List("sleepMs", "nowMs"))
    val buildDir = Files.createTempDirectory("formosa-provider-time-")
    val (_, sourcePaths) = ProviderManifest.materializeSources("time", "posix", buildDir)
    assert(sourcePaths.nonEmpty)
    assert(sourcePaths.forall(Files.exists(_)))

  test("loads the terminal provider manifest"):
    val manifest = ProviderManifest.load("terminal", "posix")
    assertEquals(manifest.builtins.map(_.name), List("printLine", "terminalEnableRaw", "terminalRestore", "readKey"))

  test("loads the filesystem provider manifest"):
    val manifest = ProviderManifest.load("fs", "posix")
    assertEquals(
      manifest.builtins.map(_.name),
      List("fsStat", "fsReadText", "fsWriteText", "fsAppendText", "fsReadBytes", "fsWriteBytes", "fsAppendBytes")
    )

  test("loads the environment provider manifest"):
    val manifest = ProviderManifest.load("env", "posix")
    assertEquals(manifest.builtins.map(_.name), List("envGet", "envHas", "envSet", "envUnset"))

  test("loads the process provider manifest"):
    val manifest = ProviderManifest.load("process", "posix")
    assertEquals(manifest.builtins.map(_.name), List("processRun"))

  test("loads the logging provider manifest"):
    val manifest = ProviderManifest.load("log", "posix")
    assertEquals(manifest.builtins.map(_.name), List("logInfo", "logWarn", "logError"))
