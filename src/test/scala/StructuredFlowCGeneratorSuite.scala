import lang.{FieldDef, Port, ProgramDef, StructDef}
import lang.compiler.StructuredFlowCGenerator
import lang.model.{BlockDef, FormosaType}
import lang.model.flow.OrderedFlow
import lang.parser.Parser
import lang.source.SourceTemplateEngine
import testsupport.TestSupport.*

class StructuredFlowCGeneratorSuite extends munit.FunSuite:

  private def parse(src: String): ProgramDef = unwrap(Parser.parseProgramDef(src))

  private def renderFlow(src: String, flowName: String): String =
    val program = parse(src)
    val blockDefs = program.blocks.map(block => block.name -> block).toMap
    val builtinDefs = program.builtins.map(builtin => builtin.name -> builtin).toMap
    val allFlows = program.orderedFlows.map(flow => flow.name -> flow).toMap
    val flow = allFlows.getOrElse(flowName, fail(s"Missing flow '$flowName'"))
    StructuredFlowCGenerator.renderFlow(flow, blockDefs, builtinDefs, allFlows - flowName, program.structs, includeTypes = "")

  test("renders array typedefs after named element structs and before owning structs"):
    val flight = StructDef("Flight", List(FieldDef("id", FormosaType.Int32)))
    val seed = StructDef(
      "FlightSeedData",
      List(FieldDef("flights", FormosaType.Array(FormosaType.Named("Flight"), 6)))
    )

    val c = SourceTemplateEngine.renderStructTypedefs(List(flight, seed))
    val flightIdx = c.indexOf("} Flight;")
    val arrayIdx = c.indexOf("} __fm_arr_Flight_6;")
    val seedIdx = c.indexOf("} FlightSeedData;")

    assert(flightIdx >= 0, c)
    assert(arrayIdx > flightIdx, c)
    assert(seedIdx > arrayIdx, c)

  test("renders if expressions as structured C branches"):
    val src =
      """### add(a: int, b: int) -> int
        |Returns sum.
        |- add(a=1, b=2) == 3
        |
        |### Flow: Helper(flag: bool, n: int) -> result: int
        |result =
        |  if flag then
        |    do:
        |      x = add(n, 1)
        |      yield x
        |  else
        |    do:
        |      yield 0
        |""".stripMargin

    val c = renderFlow(src, "Helper")
    assert(c.contains("Helper("))
    assert(c.contains("if (in_flag)"))
    assert(c.contains("add(in_n, 1);"))
    assert(c.contains("result = "))
    assert(c.contains("result = 0;"))
    assert(c.contains("return result;"))

  test("renders boolean combinators through nested structured branches"):
    val src =
      """### left(flag: bool) -> bool
        |Returns flag unchanged.
        |- left(flag=true) == true
        |
        |### right(flag: bool) -> bool
        |Returns flag unchanged.
        |- right(flag=true) == true
        |
        |### other(flag: bool) -> bool
        |Returns flag unchanged.
        |- other(flag=true) == true
        |
        |### Flow: Helper(flag: bool) -> result: bool
        |result = left(flag) and right(flag) or not other(flag)
        |""".stripMargin

    val c = renderFlow(src, "Helper")
    assert(c.contains("bool __anf1 = left(in_flag);"))
    assert(c.contains("if (__anf1)"))
    assert(c.contains("__anf2 = right(in_flag);"))
    assert(c.contains("if (__anf2)"))
    assert(c.contains("other(in_flag);"))
    assert(c.contains("result = true;"))
    assert(c.contains("result = false;"))
    assert(c.contains("return result;"))

  test("renders string match expressions through strcmp comparisons"):
    val src =
      """### Flow: Helper(method: string) -> result: int
        |result =
        |  method match
        |    case "GET": 1
        |    case "POST": 2
        |    default: 0
        |""".stripMargin

    val c = renderFlow(src, "Helper")
    assert(c.contains("strcmp(in_method, \"GET\")"))
    assert(c.contains("strcmp(in_method, \"POST\")"))
    assert(c.contains("result = 1;"))
    assert(c.contains("result = 2;"))
    assert(c.contains("result = 0;"))
    assert(c.contains("return result;"))

  test("accepts numeric widening for long match scrutinees"):
    val src =
      """### Flow: Helper(n: long) -> result: int
        |result =
        |  n match
        |    case 1: 10
        |    default: 0
        |""".stripMargin

    val c = renderFlow(src, "Helper")
    assert(c.contains("if ((in_n == 1))"))
    assert(c.contains("result = 10;"))
    assert(c.contains("result = 0;"))

  test("rejects mismatched match case types during structured codegen"):
    val src =
      """### Flow: Helper(method: string) -> result: int
        |result =
        |  method match
        |    case 1: 10
        |    default: 0
        |""".stripMargin

    val err = intercept[RuntimeException](renderFlow(src, "Helper"))
    assert(err.getMessage.contains("Match case type mismatch"))

  test("rejects unsupported match scrutinee types during structured codegen"):
    val src =
      """## Struct: Route
        |- id: int
        |
        |### Flow: Helper(route: Route) -> result: int
        |result =
        |  route match
        |    case 1: 10
        |    default: 0
        |""".stripMargin

    val err = intercept[RuntimeException](renderFlow(src, "Helper"))
    assert(err.getMessage.contains("Match supports only int, long, double, bool, and string scrutinees"))

  test("rejects non-unit branches in statement-form match"):
    val src =
      """### Flow: Helper(routeId: int) -> unit
        |routeId match
        |  case 1: 10
        |  default: 20
        |""".stripMargin

    val err = intercept[RuntimeException](renderFlow(src, "Helper"))
    assert(err.getMessage.contains("Statement-form match branches must be unit"))

  test("rejects non-bool operands for boolean combinators during structured codegen"):
    val andSrc =
      """### Flow: Helper(n: int, flag: bool) -> result: bool
        |result = n and flag
        |""".stripMargin

    val andErr = intercept[RuntimeException](renderFlow(andSrc, "Helper"))
    assert(andErr.getMessage.contains("If condition must be bool"))

    val notSrc =
      """### Flow: Helper(n: int) -> result: bool
        |result = not n
        |""".stripMargin

    val notErr = intercept[RuntimeException](renderFlow(notSrc, "Helper"))
    assert(notErr.getMessage.contains("If condition must be bool"))

  test("renders loop expressions as structured while loops with recur and yield control"):
    val src =
      """### lt(a: int, b: int) -> bool
        |Returns true if a is less than b.
        |- lt(a=1, b=2) == true
        |
        |### add(a: int, b: int) -> int
        |Returns sum.
        |- add(a=1, b=2) == 3
        |
        |### Flow: Helper(n: int) -> result: int
        |result =
        |  loop (i = 0, acc = 0):
        |    if lt(i, n) then
        |      recur(add(i, 1), add(acc, i))
        |    else
        |      yield acc
        |""".stripMargin

    val c = renderFlow(src, "Helper")
    assert(c.contains("Helper("))
    assert(c.contains("while (1) {"))
    assert(c.contains("bool __anf1 = lt(i, in_n);"))
    assert(c.contains("if (__anf1)"))
    assert(c.contains("i__next"))
    assert(c.contains("acc__next"))
    assert(c.contains("continue;"))
    assert(c.contains("result = acc;"))
    assert(c.contains("break;"))
    assert(c.contains("return result;"))

  test("renders array literals and indexing via array wrapper types"):
    val src =
      """### Flow: Helper() -> result: int
        |values = [4, 5, 6]
        |result = values[1]
        |""".stripMargin

    val c = renderFlow(src, "Helper")
    assert(c.contains("__fm_arr_int_3 values = ((__fm_arr_int_3){ .data = { 4, 5, 6 } });"))
    assert(c.contains("int32_t result = (values).data[1];"))
    assert(c.contains("return result;"))
