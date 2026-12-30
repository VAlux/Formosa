import lang.ProgramDef
import lang.model.{OrderedAtom, OrderedStmt, OrderedValue}
import lang.model.flow.{FlowExpr, FlowLiteral, FlowStmt, OrderedFlow}
import lang.model.flow.Flow.{FlowBinding, OrderedBinding}
import lang.model.test.{TestAssertion, TestStmt}
import lang.parser.Parser
import testsupport.TestSupport.*
import versioning.Fingerprint

class OperatorSuite extends munit.FunSuite:
  private def show(expr: FlowExpr): String = expr match
    case FlowExpr.Binary(op, l, r, _)         => s"(${show(l)} ${op.token} ${show(r)})"
    case FlowExpr.Negate(arg, _)              => s"(-${show(arg)})"
    case FlowExpr.IfThenElse(c, y, n)         => s"if(${show(c)}, ${show(y)}, ${show(n)})"
    case FlowExpr.Call(_, name, args)         => args.map(show).mkString(s"$name(", ", ", ")")
    case FlowExpr.Field(t, name)              => s"${show(t)}.$name"
    case FlowExpr.Var(name)                   => name
    case FlowExpr.Literal(FlowLiteral.Int32(n))   => n.toString
    case FlowExpr.Literal(FlowLiteral.Int64(n))   => s"${n}L"
    case FlowExpr.Literal(FlowLiteral.Float64(n)) => s"${n}d"
    case FlowExpr.Literal(FlowLiteral.Bool(b))    => b.toString
    case other                                => other.toString

  private val prelude =
    """enum Phase
      |  Focus
      |  Break
      |struct Timer
      |  left: long
      |  phase: Phase
      |flow same(b: bool) -> out: bool
      |  out = b
      |""".stripMargin

  private def flow(output: String, expression: String): String =
    s"""${prelude}flow f(a: int, b: int, l: long, d: double, s: string, p: Phase, t: Timer) -> out: $output
       |  first = a
       |  out = $expression
       |""".stripMargin

  private def body(program: ProgramDef): FlowExpr =
    program.flows.last.statements.last match
      case FlowStmt.Let(FlowBinding("out", expr, _)) => expr
      case other                                  => fail(s"Unexpected statement $other")

  private def parsed(output: String, expression: String): String =
    show(body(unwrap(Parser.parseProgramDef(flow(output, expression)))))

  private def rejected(output: String, expression: String): String =
    val report = expectFailure(Parser.parseProgramDef(flow(output, expression)))
    val expectedLine = prelude.linesIterator.size + 3
    assertEquals(report.diagnostics.flatMap(_.source.map(_.line)).distinct, Vector(expectedLine), render(report))
    render(report)

  test("binds arithmetic operators by precedence from left to right"):
    assertEquals(parsed("int", "a + b * 2 - 3"), "((a + (b * 2)) - 3)")
    assertEquals(parsed("int", "(a + b) * 2 / 3 % 5"), "((((a + b) * 2) / 3) % 5)")
    assertEquals(parsed("int", "-a * b"), "((-a) * b)")
    assertEquals(parsed("int", "-(a + b)"), "(-(a + b))")

  test("reads a minus after an operand as subtraction with any spacing"):
    for text <- List("a-1", "a - 1", "a -1", "a- 1") do assertEquals(parsed("int", text), "(a - 1)")
    assertEquals(parsed("int", "a - -1"), "(a - -1)")
    assertEquals(parsed("int", "-3"), "-3")

  test("binds comparisons looser than arithmetic and tighter than boolean operators"):
    assertEquals(parsed("bool", "a + 1 <= b"), "((a + 1) <= b)")
    assertEquals(parsed("bool", "not a == b"), "if((a == b), false, true)")
    assertEquals(parsed("bool", "a>b and a!=0"), "if((a > b), (a != 0), false)")

  test("accepts comparisons as call arguments, including named ones"):
    assertEquals(parsed("bool", "same(a == b)"), "same((a == b))")
    assertEquals(parsed("bool", "same(b=a == b)"), "same((a == b))")

  test("gives an integer literal the type of the other side or the destination"):
    assertEquals(parsed("bool", "l == 0"), "(l == 0L)")
    assertEquals(parsed("bool", "0 < t.left"), "(0L < t.left)")
    assertEquals(parsed("long", "(1 + 2) * l"), "((1L + 2L) * l)")
    assertEquals(parsed("long", "1 + 2"), "(1L + 2L)")
    assertEquals(parsed("double", "d * 2"), "(d * 2.0d)")
    assertEquals(parsed("long", "l + (if a > b then 1 else -1)"), "(l + if((a > b), 1L, -1L))")

  test("gives a decimal literal the type of a float operand"):
    val ok = "flow Main(w: float) -> r: float\n  r = w * 6.25 + 1 - (if w > 0.5 then 1.5 else 2)"
    assert(Parser.parseProgramDef(ok).isRight)
    assert(Parser.parseProgramDef("flow Main(w: float, d: double) -> r: float\n  r = w * d").isLeft)

  test("compares enums, strings and booleans for equality"):
    unwrap(Parser.parseProgramDef(flow("bool", "p == Phase.Focus and t.phase != p")))
    unwrap(Parser.parseProgramDef(flow("bool", "s == \"a = b\" or same(true) != false")))

  test("orders strings"):
    unwrap(Parser.parseProgramDef(flow("bool", "s < \"b\" and \"a\" <= s or s > s + \"x\" or s >= \"\"")))
    assert(rejected("bool", "s < a").contains("found string and int"))

  test("reports operand errors at the line of the expression"):
    assert(rejected("bool", "a == l").contains("found int and long. Convert with intToLong or longToInt"))
    assert(rejected("long", "a + b").contains("Expected long, but '+' gives int"))
    assert(rejected("string", "s - s").contains("Operator '-' supports numbers, found string"))
    assert(rejected("bool", "p < Phase.Focus").contains("Operator '<' supports numbers and string, found Phase"))
    assert(rejected("bool", "t == t").contains("Operator '==' supports numbers, bool, string, html and enums, found Timer"))
    assert(rejected("double", "d % 2").contains("Operator '%' supports int and long, found double"))
    assert(rejected("bool", "a < b < 3").contains("Comparisons cannot be chained"))

  test("folds constants with wrapping and zero division"):
    def folded(expression: String): FlowLiteral =
      unwrap(Parser.parseProgramDef(flow("int", expression))).orderedFlows.last.statements.last match
        case OrderedStmt.Let(OrderedBinding(_, OrderedValue.Atom(OrderedAtom.Literal(value)))) => value
        case other => fail(s"Unexpected statement $other")
    assertEquals(folded("2147483647 + 1"), FlowLiteral.Int32(Int.MinValue))
    assertEquals(folded("7 / 0"), FlowLiteral.Int32(0))
    assertEquals(folded("7 % 0"), FlowLiteral.Int32(0))
    assertEquals(folded("-7 / 2"), FlowLiteral.Int32(-3))

  test("accepts operators in loop control and region results"):
    val program = unwrap(Parser.parseProgramDef(
      """flow found(n: int) -> out: bool
        |  out =
        |    loop (i = 0):
        |      if i >= n then
        |        yield i == n
        |      else
        |        do:
        |          next = i + 1
        |          recur(next)
        |flow whole(n: int) -> out: int
        |  var i = 0
        |  while i < n and i != 7:
        |    i := i + 1
        |  out = i
        |flow nested(n: int) -> out: bool
        |  out =
        |    do:
        |      m = n + 1
        |      yield m == 2
        |""".stripMargin))
    assertEquals(program.flows.size, 3)

  test("splits an expectation at its comparison only when the comparison is outermost"):
    def assertion(text: String): TestAssertion =
      val program = unwrap(Parser.parseProgramDef(
        s"""flow id(x: int) -> out: int
           |  out = x
           |  test operators
           |    expect $text
           |""".stripMargin))
      program.flows.head.tests.head.statements.collectFirst { case TestStmt.Expect(a, _) => a }.get
    assert(assertion("id(1) + 1 == 2").isInstanceOf[TestAssertion.Compare])
    assert(assertion("id(3) == if id(1) > 0 and true then 3 else 4").isInstanceOf[TestAssertion.Compare])
    assert(assertion("id(1) == 1 and id(2) == 2").isInstanceOf[TestAssertion.Bool])
    assert(assertion("not id(1) == 2").isInstanceOf[TestAssertion.Bool])
    assert(assertion("(id(1) == 1)").isInstanceOf[TestAssertion.Bool])

  test("ignores source positions in fingerprints but not operators"):
    def hash(text: String): String = Fingerprint.hash(unwrap(Parser.parseProgramDef(text)).flows.last.statements)
    val source = flow("int", "a + b")
    assertEquals(hash(source), hash("// moved\n\n" + source))
    assertNotEquals(hash(source), hash(source.replace("a + b", "a - b")))

  test("reports an output of the wrong type when parsing"):
    def message(source: String): String =
      Parser.parseProgramDef(source).left.toOption.get.diagnostics.map(_.message).mkString
    def body(signature: String, lines: String*): String =
      message(s"flow f($signature\n${lines.map("  " + _).mkString("\n")}\n")
    assertEquals(body("a: int) -> r: double", "r = a"), "Output 'r' has type double, found int")
    assertEquals(body("a: int) -> r: string", "r = a"),
      "Output 'r' has type string, found int. Put a number into text with f\"{value}\"")
    assertEquals(body("a: int) -> r: long", "var r = a", "r := a"),
      "Output 'r' has type long, found int. Convert with intToLong or longToInt")
    assertEquals(body("a: int) -> r: bool", "r = [a, 2][0]"), "Output 'r' has type bool, found int")

  test("number literals take the output type"):
    unwrap(Parser.parseProgramDef(
      """flow a() -> r: double
        |  r = 1
        |flow b(x: bool) -> r: long
        |  r = if x then 1 else 2
        |flow c() -> r: float
        |  var r = 1.5
        |  r := 2
        |""".stripMargin))
