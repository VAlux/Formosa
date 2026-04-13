import lang.{ImportResolver, StdlibBundle}

import java.nio.file.Files

class StdlibBundleSuite extends munit.FunSuite:

  test("loads bundled stdlib source"):
    val tempDir = Files.createTempDirectory("formosa-stdlib-source-")
    val main = tempDir.resolve("main.md")
    Files.writeString(
      main,
      """@import std/math.md
        |### Flow: Main(n: int) -> result: int
        |result = twiceInc(n)
        |""".stripMargin
    )

    val program = ImportResolver.load(main)

    assertEquals(program.blocks.map(_.name), List("inc"))
    assertEquals(program.flows.map(_.name), List("twiceInc", "Main"))

  test("loads bundled stdlib crystallized block artifact"):
    val tempDir = Files.createTempDirectory("formosa-stdlib-bundle-")
    val main = tempDir.resolve("main.md")
    Files.writeString(main, "@import std/math.md\n### Flow: Main(n: int) -> result: int\nresult = inc(n)\n")

    val program = ImportResolver.load(main)
    val blockDef = program.blocks.find(_.name == "inc").getOrElse(fail("expected stdlib inc block"))
    val loaded = StdlibBundle.tryLoadBlock(blockDef)

    assert(loaded.nonEmpty, "expected bundled stdlib block artifact to load")
    assert(loaded.get.cSource.contains("return x + 1;"))
