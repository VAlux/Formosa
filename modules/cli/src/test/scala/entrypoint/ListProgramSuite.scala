package entrypoint

import backend.go.GoBackend
import lang.parser.Parser
import testsupport.TestSupport.unwrap

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.file.{Files, Path}

class ListProgramSuite extends munit.FunSuite:
  private def run(dir: Path, args: String*): (Int, String) =
    val out = ByteArrayOutputStream()
    val stream = PrintStream(out)
    val exit = Console.withOut(stream)(Console.withErr(stream) {
      Main.run(args.toArray, () => fail("Provider settings are not needed"), dir.resolve(".formosa"))
    })
    exit.value -> out.toString("UTF-8")

  private def write(dir: Path, name: String, text: String): String = Files.writeString(dir.resolve(name), text).toString

  test("proofs accept the length of an array and reject lists"):
    val dir = Files.createTempDirectory("formosa-lists-")
    val main = write(
      dir,
      "main.fz",
      """flow last(xs: [int: 3]) -> out: int
        |  @ensures result == xs[2]
        |  out = xs[xs.length - 1]
        |
        |flow size(xs: [int: 3]) -> out: int
        |  @ensures result >= 0
        |  out = list<int>[1, 2].map(x => x).length
        |""".stripMargin
    )
    val (proven, text) = run(dir, "verify", main, "--flow", "last")
    assertEquals(proven, 0, text)
    val (rejected, reason) = run(dir, "verify", main, "--flow", "size")
    assertEquals(rejected, 1)
    assert(reason.contains("Unsupported verification of 'size' (lists)"), reason)
