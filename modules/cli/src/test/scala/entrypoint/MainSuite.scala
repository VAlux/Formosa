package entrypoint

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.file.{Files, Paths}

class MainSuite extends munit.FunSuite:

  test("validateProgramPath returns a user-facing error for a missing program file"):
    val missingPath = Paths.get("examples", "does-not-exist.fz")

    val result = Main.validateProgramPath(missingPath)

    assertEquals(
      result,
      Left(s"Program file not found: ${missingPath.toAbsolutePath.normalize()}")
    )

  test("run renders a diagnostic and exits non-zero for a missing parse target"):
    val stderr = ByteArrayOutputStream()
    val exitCode =
      Console.withErr(PrintStream(stderr)) {
        Main.run(Array("parse", "examples/does-not-exist.fz"))
      }

    val rendered = stderr.toString("UTF-8")
    assertEquals(exitCode, Main.ExitCode.ERROR)
    assert(rendered.contains("[internal]"), rendered)
    assert(rendered.contains("Program file not found"), rendered)
    assert(!rendered.contains("java.lang"), rendered)

  test("run renders a parsing diagnostic for malformed source without a stack trace"):
    val file = Files.createTempFile("formosa-main-suite-", ".fz")
    Files.writeString(file, "flow Main() -> result: int\n  result =\n")

    val stderr = ByteArrayOutputStream()
    val exitCode =
      Console.withErr(PrintStream(stderr)) {
        Main.run(Array("parse", file.toString))
      }

    val rendered = stderr.toString("UTF-8")
    assertEquals(exitCode, Main.ExitCode.ERROR)
    assert(rendered.contains("[parsing]"), rendered)
    assert(rendered.contains(file.toString), rendered)
    assert(!rendered.contains("java.lang"), rendered)

  test("directs users of old program paths to the .fz migration"):
    val error = Main.validateProgramPath(Paths.get("examples", "add.md")).left.toOption.get
    assert(error.contains("Markdown") && error.contains(".fz"), error)

  test("parse and test write no files"):
    val dir = Files.createTempDirectory("formosa-read-only-")
    val base = dir.resolve(".formosa")
    val file = Files.writeString(dir.resolve("main.fz"),
      """flow same(n: int) -> out: int
        |  out = n
        |
        |  test one
        |    expect same(1) == 1
        |""".stripMargin)
    for command <- List("parse", "test") do
      val exit = Main.run(Array(command, file.toString), () => config.FormosaConfig.load(base), base)
      assertEquals(exit, Main.ExitCode.SUCCESS)
      assert(Files.notExists(base), command)
