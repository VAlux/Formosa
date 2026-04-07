import runtime.ProviderManifest

import java.nio.file.Paths

class ProviderManifestSuite extends munit.FunSuite:

  private val providerRoot = Paths.get("runtime/providers")

  test("loads the time provider manifest"):
    val manifest = ProviderManifest.load(providerRoot, "time", "posix")
    assertEquals(manifest.family, "time")
    assertEquals(manifest.implementation, "posix")
    assertEquals(manifest.builtins.map(_.name), List("sleepMs", "nowMs"))
    assert(manifest.sourcePaths(providerRoot.resolve("time").resolve("posix")).nonEmpty)

  test("loads the terminal provider manifest"):
    val manifest = ProviderManifest.load(providerRoot, "terminal", "posix")
    assertEquals(manifest.builtins.map(_.name), List("terminalEnableRaw", "terminalRestore", "readKey"))
