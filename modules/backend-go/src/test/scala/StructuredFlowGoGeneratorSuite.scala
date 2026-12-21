import lang.{FieldDef, ProgramDef, StructDef}
import lang.compiler.{GoToolchain, StructuredFlowGoGenerator}
import lang.model.FormosaType
import lang.parser.Parser
import _root_.backend.go.source.GoSourceTemplateEngine
import testsupport.TestSupport.*

class StructuredFlowGoGeneratorSuite extends munit.FunSuite:

  private def parse(src: String): ProgramDef = unwrap(Parser.parseProgramDef(src))

  private def renderFlow(src: String, flowName: String): String =
    val program = parse(src)
    val blockDefs = program.blocks.map(block => block.name -> block).toMap
    val builtinDefs = program.builtins.map(builtin => builtin.name -> builtin).toMap
    val allFlows = program.orderedFlows.map(flow => flow.name -> flow).toMap
    val flow = allFlows.getOrElse(flowName, fail(s"Missing flow '$flowName'"))
    StructuredFlowGoGenerator.renderFlow(flow, blockDefs, builtinDefs, allFlows - flowName, program.structs)

  private def assertGoBranchLayout(go: String): Unit =
    val lines = go.linesIterator.toList.map(_.trim)
    val standaloneOpeningBrace = lines.zipWithIndex.collect { case ("{", idx) => idx + 1 }
    val standaloneElse = lines.zipWithIndex.collect { case ("else", idx) => idx + 1 }
    assert(
      standaloneOpeningBrace.isEmpty,
      s"Go branch generation emitted standalone opening brace(s) on line(s) ${standaloneOpeningBrace.mkString(", ")}:\n$go"
    )
    assert(
      standaloneElse.isEmpty,
      s"Go branch generation emitted standalone else line(s) on line(s) ${standaloneElse.mkString(", ")}:\n$go"
    )
    assert(go.contains("} else {"), s"Go branch generation should keep else on the closing-brace line:\n$go")
    assertGofmtAccepts(go)

  private def assertGofmtAccepts(go: String): Unit =
    val result = GoToolchain.gofmt(go)
    assert(result.success, s"gofmt rejected generated Go:\n${result.stderr}\n$go")

  test("renders Go struct definitions with fixed array fields"):
    val flight = StructDef("Flight", List(FieldDef("id", FormosaType.Int32)))
    val seed = StructDef(
      "FlightSeedData",
      List(FieldDef("flights", FormosaType.Array(FormosaType.Named("Flight"), 6)))
    )

    val go = GoSourceTemplateEngine.renderTypeDefinitions(List(flight, seed))

    assert(go.contains("type Flight struct"), go)
    assert(go.contains("Id int32 `json:\"id\"`"), go)
    assert(go.contains("Flights [6]Flight `json:\"flights\"`"), go)

  test("renders if expressions as structured Go branches"):
    val src =
      """block add(a: int, b: int) -> int
        |  Returns sum.
        |  - add(a=1, b=2) == 3
        |
        |flow Helper(flag: bool, n: int) -> result: int
        |  result =
        |    if flag then
        |      do:
        |        x = add(n, 1)
        |        yield x
        |    else
        |      do:
        |        yield 0
        |""".stripMargin

    val go = renderFlow(src, "Helper")
    assert(go.contains("Helper("))
    assert(go.contains("if in_flag {"))
    assert(go.contains("} else {"))
    assert(go.contains("add(in_n, 1)"))
    assert(go.contains("var result int32"))
    assert(go.contains("result = 0"))
    assert(go.contains("return result"))
    assertGoBranchLayout(go)

  test("renders discarded unit conditionals with Go branch braces on the control-flow lines"):
    val src =
      """block noop() -> unit
        |  Does nothing.
        |
        |flow Helper(flag: bool) -> unit
        |  _ =
        |    if flag then
        |      do:
        |        noop()
        |        yield unit
        |    else
        |      do:
        |        yield unit
        |""".stripMargin

    val go = renderFlow(src, "Helper")
    assert(go.contains("if in_flag {"))
    assert(go.contains("noop()"))
    assert(go.contains("} else {"))
    assertGoBranchLayout(go)

  test("renders boolean combinators through nested structured branches"):
    val src =
      """block left(flag: bool) -> bool
        |  Returns flag unchanged.
        |  - left(flag=true) == true
        |
        |block right(flag: bool) -> bool
        |  Returns flag unchanged.
        |  - right(flag=true) == true
        |
        |block other(flag: bool) -> bool
        |  Returns flag unchanged.
        |  - other(flag=true) == true
        |
        |flow Helper(flag: bool) -> result: bool
        |  result = left(flag) and right(flag) or not other(flag)
        |""".stripMargin

    val go = renderFlow(src, "Helper")
    assert(go.contains("var __anf1 bool = left(in_flag)"))
    assert(go.contains("if __anf1 {"))
    assert(go.contains("__anf2 = right(in_flag)"))
    assert(go.contains("if __anf2 {"))
    assert(go.contains("other(in_flag)"))
    assert(go.contains("result = true"))
    assert(go.contains("result = false"))
    assert(go.contains("return result"))
    assertGoBranchLayout(go)

  test("renders string match expressions through Go equality"):
    val src =
      """flow Helper(method: string) -> result: int
        |  result =
        |    method match
        |      case "GET": 1
        |      case "POST": 2
        |      default: 0
        |""".stripMargin

    val go = renderFlow(src, "Helper")
    assert(go.contains("in_method == \"GET\""))
    assert(go.contains("in_method == \"POST\""))
    assertGoBranchLayout(go)
    assert(go.contains("result = 1"))
    assert(go.contains("result = 2"))
    assert(go.contains("result = 0"))
    assert(go.contains("return result"))

  test("accepts numeric widening for long match scrutinees"):
    val src =
      """flow Helper(n: long) -> result: int
        |  result =
        |    n match
        |      case 1: 10
        |      default: 0
        |""".stripMargin

    val go = renderFlow(src, "Helper")
    assert(go.contains("if (in_n == int64(1)) {"))
    assertGoBranchLayout(go)
    assert(go.contains("result = 10"))
    assert(go.contains("result = 0"))

  test("rejects mismatched match case types during structured codegen"):
    val src =
      """flow Helper(method: string) -> result: int
        |  result =
        |    method match
        |      case 1: 10
        |      default: 0
        |""".stripMargin

    val err = intercept[RuntimeException](renderFlow(src, "Helper"))
    assert(err.getMessage.contains("Match case type mismatch"))

  test("rejects unsupported match scrutinee types during structured codegen"):
    val src =
      """struct Route
        |  id: int
        |
        |flow Helper(route: Route) -> result: int
        |  result =
        |    route match
        |      case 1: 10
        |      default: 0
        |""".stripMargin

    val err = intercept[RuntimeException](renderFlow(src, "Helper"))
    assert(err.getMessage.contains("Match supports only int, long, double, bool, and string scrutinees"))

  test("rejects non-unit branches in statement-form match"):
    val src =
      """flow Helper(routeId: int) -> unit
        |  routeId match
        |    case 1: 10
        |    default: 20
        |""".stripMargin

    val err = intercept[RuntimeException](renderFlow(src, "Helper"))
    assert(err.getMessage.contains("Statement-form match branches must be unit"))

  test("rejects non-bool operands for boolean combinators during structured codegen"):
    val andSrc =
      """flow Helper(n: int, flag: bool) -> result: bool
        |  result = n and flag
        |""".stripMargin

    val andErr = intercept[RuntimeException](renderFlow(andSrc, "Helper"))
    assert(andErr.getMessage.contains("If condition must be bool"))

    val notSrc =
      """flow Helper(n: int) -> result: bool
        |  result = not n
        |""".stripMargin

    val notErr = intercept[RuntimeException](renderFlow(notSrc, "Helper"))
    assert(notErr.getMessage.contains("If condition must be bool"))

  test("renders loop expressions as structured Go loops with recur and yield control"):
    val src =
      """block lt(a: int, b: int) -> bool
        |  Returns true if a is less than b.
        |  - lt(a=1, b=2) == true
        |
        |block add(a: int, b: int) -> int
        |  Returns sum.
        |  - add(a=1, b=2) == 3
        |
        |flow Helper(n: int) -> result: int
        |  result =
        |    loop (i = 0, acc = 0):
        |      if lt(i, n) then
        |        recur(add(i, 1), add(acc, i))
        |      else
        |        yield acc
        |""".stripMargin

    val go = renderFlow(src, "Helper")
    assert(go.contains("Helper("))
    assert(go.contains("for {"))
    assert(go.contains("var __anf1 bool = lt(i, in_n)"))
    assert(go.contains("if __anf1 {"))
    assert(go.contains("i__next"))
    assert(go.contains("acc__next"))
    assert(go.contains("continue"))
    assert(go.contains("result = acc"))
    assert(go.contains("break"))
    assert(go.contains("return result"))
    assertGoBranchLayout(go)

  test("literal recur arguments preserve the declared loop width"):
    val src =
      """flow Helper(b: bool, n: int) -> r: int
        |  r = loop (active = b, i = n):
        |    if active then
        |      recur(false, 0)
        |    else
        |      yield i
        |""".stripMargin
    val go = renderFlow(src, "Helper")
    assert(go.contains("var i__next int32 = 0"), go)

  test("renders array literals and indexing via Go fixed arrays"):
    val src =
      """flow Helper() -> result: int
        |  values = [4, 5, 6]
        |  result = values[1]
        |""".stripMargin

    val go = renderFlow(src, "Helper")
    assert(go.contains("var values [3]int32 = [3]int32{4, 5, 6}"))
    assert(go.contains("var result int32 = values[1]"))
    assert(go.contains("return result"))
