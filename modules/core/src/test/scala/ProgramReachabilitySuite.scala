import lang.ProgramTrace
import lang.parser.Parser
import testsupport.TestSupport.*

class ProgramReachabilitySuite extends munit.FunSuite:

  test("collects only blocks, builtins, and flows reachable from Main"):
    val program = unwrap(Parser.parseProgramDef(
      """### usedBlock(x: int) -> result: int
        |Returns x + 1.
        |- usedBlock(x=1) == 2
        |
        |### unusedBlock(x: int) -> result: int
        |Returns x.
        |- unusedBlock(x=1) == 1
        |
        |### Builtin: usedBuiltin() -> result: int
        |@effects random
        |Returns a pseudo-random integer.
        |
        |### Builtin: unusedBuiltin() -> result: int
        |@effects random
        |Returns another pseudo-random integer.
        |
        |### Flow: helper(x: int) -> result: int
        |temp = usedBlock(x)
        |result = usedBuiltin()
        |
        |### Flow: unusedHelper(x: int) -> result: int
        |result = unusedBlock(x)
        |
        |### Flow: Main(x: int) -> result: int
        |result = helper(x)
        |""".stripMargin
    ))

    val reachable = unwrap(ProgramTrace.from(program))

    assertEquals(reachable.blocks.keySet, Set("usedBlock"))
    assertEquals(reachable.builtins.keySet, Set("usedBuiltin"))
    assertEquals(reachable.flows.keySet, Set("helper"))

  test("follows ${name()} references from a reachable StaticAsset to its building blocks"):
    val program = unwrap(Parser.parseProgramDef(
      """### StaticAsset: leaf() -> body: string
        |@content-type text/html
        |
        |```html
        |<p>leaf</p>
        |```
        |
        |### StaticAsset: composer() -> body: string
        |@content-type text/html
        |
        |```html
        |<section>${leaf()}</section>
        |```
        |
        |### StaticAsset: unreachableLeaf() -> body: string
        |@content-type text/html
        |
        |```html
        |<p>not called</p>
        |```
        |
        |### Flow: Main() -> body: string
        |body = composer()
        |""".stripMargin
    ))

    val reachable = unwrap(ProgramTrace.from(program))

    assertEquals(reachable.blocks.keySet, Set("composer", "leaf"))

  test("captures stdlib helper flows reachable through Main"):
    val program = unwrap(Parser.parseProgramDef(
      """### helper(x: int) -> result: int
        |Returns x + 1.
        |- helper(x=1) == 2
        |
        |### Flow: twice(x: int) -> result: int
        |first = helper(x)
        |result = helper(first)
        |
        |### Flow: Main(x: int) -> result: int
        |result = twice(x)
        |""".stripMargin
    ))

    val reachable = unwrap(ProgramTrace.from(program))

    assertEquals(reachable.blocks.keySet, Set("helper"))
    assertEquals(reachable.flows.keySet, Set("twice"))
