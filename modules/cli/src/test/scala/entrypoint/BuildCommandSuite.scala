package entrypoint

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.file.Files
import scala.sys.process.*

class BuildCommandSuite extends munit.FunSuite:

  private def build(source: String): (Main.ExitCode, String, java.nio.file.Path) =
    val dir = Files.createTempDirectory("formosa-build-")
    val file = dir.resolve("main.fz")
    Files.writeString(file, source)
    val stderr = ByteArrayOutputStream()
    val exit = Console.withErr(PrintStream(stderr)) {
      Main.run(
        Array("build", file.toString),
        () => fail("build should not load provider settings"),
        dir.resolve(".formosa")
      )
    }
    (exit, stderr.toString("UTF-8"), dir.resolve(".formosa/build/go/main"))

  test("build links bundled blocks without provider settings"):
    val (exit, errors, binary) =
      build("@import std/foundation.fz\n\nflow Main(n: int) -> s: string\n  s = intToString(add(n, 1))\n")
    assertEquals(exit, Main.ExitCode.SUCCESS, errors)
    assertEquals(Seq(binary.toString, "41").!!.trim, "42")

  test("build names every block that still needs an implementation"):
    val (exit, errors, binary) = build(
      """block one(n: int) -> int
        |  Return n plus one.
        |
        |block two(n: int) -> int
        |  Return n plus two.
        |
        |flow Main(n: int) -> r: int
        |  r = two(one(n))
        |""".stripMargin
    )
    assertEquals(exit, Main.ExitCode.ERROR)
    assert(errors.contains("Block 'one' has no stored implementation"), errors)
    assert(errors.contains("Block 'two' has no stored implementation"), errors)
    assert(!Files.exists(binary))
