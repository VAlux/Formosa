import lang.ProgramTrace
import lang.parser.Parser
import testsupport.TestSupport.*

class ProgramReachabilitySuite extends munit.FunSuite:

  test("collects only blocks, builtins, and flows reachable from Main"):
    val program = unwrap(Parser.parseProgramDef(
      """block usedBlock(x: int) -> result: int
        |  Returns x + 1.
        |  - usedBlock(x=1) == 2
        |
        |block unusedBlock(x: int) -> result: int
        |  Returns x.
        |  - unusedBlock(x=1) == 1
        |
        |builtin usedBuiltin() -> result: int
        |  @effects random
        |  Returns a pseudo-random integer.
        |
        |builtin unusedBuiltin() -> result: int
        |  @effects random
        |  Returns another pseudo-random integer.
        |
        |flow helper(x: int) -> result: int
        |  temp = usedBlock(x)
        |  result = usedBuiltin()
        |
        |flow unusedHelper(x: int) -> result: int
        |  result = unusedBlock(x)
        |
        |flow Main(x: int) -> result: int
        |  result = helper(x)
        |""".stripMargin
    ))

    val reachable = unwrap(ProgramTrace.from(program))

    assertEquals(reachable.blocks.keySet, Set("usedBlock"))
    assertEquals(reachable.builtins.keySet, Set("usedBuiltin"))
    assertEquals(reachable.flows.keySet, Set("helper"))

  test("follows ${name()} references from a reachable StaticAsset to its building blocks"):
    val program = unwrap(Parser.parseProgramDef(
      """static asset leaf() -> body: string
        |  @content-type text/html
        |
        |  <p>leaf</p>
        |
        |static asset composer() -> body: string
        |  @content-type text/html
        |
        |  <section>${leaf()}</section>
        |
        |static asset unreachableLeaf() -> body: string
        |  @content-type text/html
        |
        |  <p>not called</p>
        |
        |flow Main() -> body: string
        |  body = composer()
        |""".stripMargin
    ))

    val reachable = unwrap(ProgramTrace.from(program))

    assertEquals(reachable.blocks.keySet, Set("composer", "leaf"))

  test("captures stdlib helper flows reachable through Main"):
    val program = unwrap(Parser.parseProgramDef(
      """block helper(x: int) -> result: int
        |  Returns x + 1.
        |  - helper(x=1) == 2
        |
        |flow twice(x: int) -> result: int
        |  first = helper(x)
        |  result = helper(first)
        |
        |flow Main(x: int) -> result: int
        |  result = twice(x)
        |""".stripMargin
    ))

    val reachable = unwrap(ProgramTrace.from(program))

    assertEquals(reachable.blocks.keySet, Set("helper"))
    assertEquals(reachable.flows.keySet, Set("twice"))
