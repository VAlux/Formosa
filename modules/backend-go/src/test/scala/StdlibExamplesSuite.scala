import entrypoint.Core
import _root_.backend.go.{GoBackend, GoStdlibBundle}
import lang.{ImportResolver, ImportSource}
import lang.compiler.TestRunner
import lang.parser.Parser
import testsupport.TestSupport.*

import java.nio.file.Files

class StdlibExamplesSuite extends munit.FunSuite:

  test("every foundation block has bundled code that passes its own examples"):
    val foundation = unwrap(ImportResolver.load(ImportSource.fromStdlib("foundation.fz")))
    foundation.blocks.foreach { block =>
      assert(GoStdlibBundle.tryLoadBlock(block, foundation.structs).nonEmpty, s"${block.name} is not bundled")
      assert(block.tests.nonEmpty, s"${block.name} has no examples")
    }
    assert(foundation.blocks.exists(_.name == "longToInt"))

    val file = Files.createTempFile("formosa-stdlib-examples-", ".fz")
    Files.writeString(file, "@import std/foundation.fz\n\nflow all() -> ok: bool\n  ok = true\n\n  test x\n    expect all()\n")
    val program = unwrap(Parser.parseProgramDef(file))
    val examples = program.blocks.flatMap(b => b.tests.map(t => t.copy(name = s"${b.name} ${t.name}")))
    val core = Core((_, _) => fail("no model calls"), 10, buildArtifacts = false, GoBackend)
    unwrap(TestRunner.run(core)(program.copy(flows = program.flows.map(_.copy(tests = examples)))))
