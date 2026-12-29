import entrypoint.Core
import _root_.backend.go.GoBackend
import lang.ImportResolver
import java.nio.file.Path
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
