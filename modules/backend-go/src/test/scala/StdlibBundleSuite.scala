import lang.ImportResolver
import _root_.backend.go.GoStdlibBundle
import testsupport.TestSupport.*

import java.nio.file.Files

class StdlibBundleSuite extends munit.FunSuite:

  test("loads bundled stdlib source"):
    val tempDir = Files.createTempDirectory("formosa-stdlib-source-")
    val main = tempDir.resolve("main.fz")
    Files.writeString(
      main,
      """@import std/foundation.fz
        |flow Main(n: int) -> result: int
        |  result = clamp(n, 0, 10)
        |""".stripMargin
    )

    val program = unwrap(ImportResolver.load(main))

    assert(program.blocks.exists(_.name == "abs"))
    assert(program.blocks.exists(_.name == "clamp"))
    assert(program.blocks.exists(_.name == "trimString"))
    assertEquals(program.flows.map(_.name), List("Main"))

  test("loads bundled stdlib crystallized block artifact"):
    val tempDir = Files.createTempDirectory("formosa-stdlib-bundle-")
    val main = tempDir.resolve("main.fz")
    Files.writeString(main, "@import std/foundation.fz\nflow Main(n: int) -> result: int\n  result = abs(n)\n")

    val program = unwrap(ImportResolver.load(main))
    val blockDef = program.blocks.find(_.name == "abs").getOrElse(fail("expected stdlib abs block"))
    val loaded = GoStdlibBundle.tryLoadBlock(blockDef)

    assert(loaded.nonEmpty, "expected bundled stdlib block artifact to load")
    assert(loaded.get.source.contains("func abs("))

  test("loads bundled stdlib artifact for nested foundation module"):
    val tempDir = Files.createTempDirectory("formosa-stdlib-string-bundle-")
    val main = tempDir.resolve("main.fz")
    Files.writeString(
      main,
      "@import std/foundation.fz\nflow Main() -> result: string\n  result = trimString(\" a \")\n"
    )

    val program = unwrap(ImportResolver.load(main))
    val blockDef = program.blocks.find(_.name == "trimString").getOrElse(fail("expected stdlib trimString block"))
    val loaded = GoStdlibBundle.tryLoadBlock(blockDef)

    assert(loaded.nonEmpty, "expected nested foundation block artifact to load")
    assert(loaded.get.source.contains("strings.TrimSpace"))

  test("loads bundled stdlib artifact when application defines unrelated structs"):
    val tempDir = Files.createTempDirectory("formosa-stdlib-bundle-extra-structs-")
    val main = tempDir.resolve("main.fz")
    Files.writeString(
      main,
      """@import std/foundation.fz
        |
        |struct AppConfig
        |
        |  name: string
        |
        |flow Main() -> result: string
        |  result = concatString("a", "b")
        |""".stripMargin
    )

    val program = unwrap(ImportResolver.load(main))
    val blockDef = program.blocks.find(_.name == "concatString").getOrElse(fail("expected stdlib concatString block"))
    val loaded = GoStdlibBundle.tryLoadBlock(blockDef, program.structs)

    assert(loaded.nonEmpty, "expected unrelated application structs not to shadow bundled stdlib")
    assert(loaded.get.source.contains("left + right"))

  test("a bundled implementation requires the exact current definition"):
    val program = unwrap(ImportResolver.load(lang.ImportSource.fromStdlib("foundation/int.fz")))
    val block = program.blocks.find(_.name == "max").get
    assert(GoStdlibBundle.tryLoadBlock(block).nonEmpty)
    assert(GoStdlibBundle.tryLoadBlock(block.copy(tests = Nil)).isEmpty)
