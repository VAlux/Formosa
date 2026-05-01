import lang.ImportResolver
import _root_.backend.go.GoStdlibBundle
import testsupport.TestSupport.*

import java.nio.file.Files

class StdlibBundleSuite extends munit.FunSuite:

  test("loads bundled stdlib source"):
    val tempDir = Files.createTempDirectory("formosa-stdlib-source-")
    val main = tempDir.resolve("main.md")
    Files.writeString(
      main,
      """@import std/foundation.md
        |### Flow: Main(n: int) -> result: int
        |result = clamp(n, 0, 10)
        |""".stripMargin
    )

    val program = unwrap(ImportResolver.load(main))

    assert(program.blocks.exists(_.name == "inc"))
    assert(program.blocks.exists(_.name == "clamp"))
    assert(program.blocks.exists(_.name == "eqString"))
    assertEquals(program.flows.map(_.name), List("Main"))

  test("loads bundled stdlib crystallized block artifact"):
    val tempDir = Files.createTempDirectory("formosa-stdlib-bundle-")
    val main = tempDir.resolve("main.md")
    Files.writeString(main, "@import std/foundation.md\n### Flow: Main(n: int) -> result: int\nresult = inc(n)\n")

    val program = unwrap(ImportResolver.load(main))
    val blockDef = program.blocks.find(_.name == "inc").getOrElse(fail("expected stdlib inc block"))
    val loaded = GoStdlibBundle.tryLoadBlock(blockDef)

    assert(loaded.nonEmpty, "expected bundled stdlib block artifact to load")
    assert(loaded.get.goSource.contains("return x + 1"))

  test("loads bundled stdlib artifact for nested foundation module"):
    val tempDir = Files.createTempDirectory("formosa-stdlib-string-bundle-")
    val main = tempDir.resolve("main.md")
    Files.writeString(
      main,
      "@import std/foundation.md\n### Flow: Main() -> result: bool\nresult = eqString(\"a\", \"a\")\n"
    )

    val program = unwrap(ImportResolver.load(main))
    val blockDef = program.blocks.find(_.name == "eqString").getOrElse(fail("expected stdlib eqString block"))
    val loaded = GoStdlibBundle.tryLoadBlock(blockDef)

    assert(loaded.nonEmpty, "expected nested foundation block artifact to load")
    assert(loaded.get.goSource.contains("left == right"))

  test("loads bundled stdlib artifact when application defines unrelated structs"):
    val tempDir = Files.createTempDirectory("formosa-stdlib-bundle-extra-structs-")
    val main = tempDir.resolve("main.md")
    Files.writeString(
      main,
      """@import std/foundation.md
        |
        |## Struct: AppConfig
        |
        |- name: string
        |
        |### Flow: Main() -> result: string
        |result = concatString("a", "b")
        |""".stripMargin
    )

    val program = unwrap(ImportResolver.load(main))
    val blockDef = program.blocks.find(_.name == "concatString").getOrElse(fail("expected stdlib concatString block"))
    val loaded = GoStdlibBundle.tryLoadBlock(blockDef, program.structs)

    assert(loaded.nonEmpty, "expected unrelated application structs not to shadow bundled stdlib")
    assert(loaded.get.goSource.contains("left + right"))

  test("loads CLI services aggregate module"):
    val tempDir = Files.createTempDirectory("formosa-stdlib-cli-services-")
    val main = tempDir.resolve("main.md")
    Files.writeString(
      main,
      """@import std/cli_services.md
        |### Flow: Main(name: string) -> result: string
        |@effects env.read, log.write
        |_ = logInfo("lookup")
        |env = envGet(name)
        |result = if env.found then env.value else ""
        |""".stripMargin
    )

    val program = unwrap(ImportResolver.load(main))

    assert(program.builtins.exists(_.name == "envGet"))
    assert(program.builtins.exists(_.name == "processRun"))
    assert(program.builtins.exists(_.name == "logInfo"))
