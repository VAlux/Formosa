import lang.parser.Parser
import testsupport.TestSupport.*

class FoundationBuiltinSuite extends munit.FunSuite:
  test("a foundation primitive propagates no effects into its caller"):
    val program = unwrap(Parser.parseProgramDef(
      """builtin stringLength(text: string) -> count: int
        |  Counts Unicode code points.
        |
        |flow Main(text: string) -> count: int
        |  count = stringLength(text)
        |""".stripMargin
    ))
    assert(program.flows.head.effectiveEffects.isEmpty)
    assertEquals(program.builtins.head.runtimeFamily, "foundation")

  test("a declaration cannot change the signature or effects of a pure primitive"):
    val invalid = List(
      "builtin stringLength(text: int) -> count: int",
      "builtin stringLength(text: string) -> count: string",
      "builtin stringLength(text: string) -> count: int\n  @effects terminal.write",
      "builtin printLine(text: string) -> unit"
    )
    invalid.foreach(source => assert(Parser.parseProgramDef(source).isLeft, source))
