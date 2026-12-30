import entrypoint.Core
import _root_.backend.go.GoBackend
import lang.ImportResolver
import java.nio.file.{Files, Path}
import lang.compiler.TestRunner
import testsupport.TestSupport.*

class StdlibExamplesSuite extends munit.FunSuite:

  test("every foundation flow has executable examples"):
    val foundation = unwrap(ImportResolver.load(Path.of("modules/core/src/main/resources/stdlib/foundation.fz")))
    assert(foundation.staticAssets.isEmpty)
    assert(foundation.flows.exists(_.name == "longToInt"))
    foundation.flows.foreach { flow =>
      assert(flow.tests.nonEmpty, s"${flow.name} has no examples")
    }
    unwrap(TestRunner.run(Core(GoBackend))(foundation))

  test("strings.length counts code points"):
    val file = Files.createTempFile("formosa-strings-", ".fz")
    Files.writeString(
      file,
      """@import std/strings.fz
        |
        |flow size(text: string) -> n: int
        |  n = strings.length(text)
        |
        |  test characters instead of bytes
        |    expect size("Formosa") == 7
        |    expect size("é漢") == 2
        |    expect size("") == 0
        |
        |  test combining marks count separately
        |    expect size("e\u0301") == 2
        |""".stripMargin
    )
    unwrap(TestRunner.run(Core(GoBackend))(unwrap(ImportResolver.load(file))))
