import lang.model.{OrderedAtom, OrderedStmt, OrderedValue}
import lang.model.flow.{FlowExpr, FlowLiteral, FlowStmt}
import lang.model.flow.Flow.{FlowBinding, OrderedBinding}
import lang.model.test.{TestAssertion, TestStmt}
import lang.parser.Parser
import testsupport.TestSupport.*

class StructUpdateSuite extends munit.FunSuite:
  private val prelude =
    """struct Timer
      |  left: long
      |  paused: bool
      |flow start(left: long) -> out: Timer
      |  out = {left: left, paused: false}
      |""".stripMargin

  private def flow(value: String): String =
    s"${prelude}flow f(t: Timer, n: int) -> out: Timer\n  first = n\n  out = $value\n"

  private def atom(value: String): (Int, OrderedAtom) =
    val statements = unwrap(Parser.parseProgramDef(flow(value))).orderedFlows.last.statements
    statements.last match
      case OrderedStmt.Let(OrderedBinding(_, OrderedValue.Atom(result))) => (statements.size, result)
      case other => fail(s"Unexpected statement $other")

  private def rejected(value: String): String =
    val report = expectFailure(Parser.parseProgramDef(flow(value)))
    assertEquals(report.diagnostics.flatMap(_.source.map(_.line)).distinct, Vector(8), render(report))
    render(report)

  test("copies the other fields from the original"):
    val (count, result) = atom("{t with paused: true}")
    // The unused binding is read once, and the update needs no temporary.
    assertEquals(count, 3)
    result match
      case OrderedAtom.Struct(fields, _) =>
        assertEquals(
          fields,
          List(
            "left" -> OrderedAtom.Field(OrderedAtom.Var("t"), "left"),
            "paused" -> OrderedAtom.Literal(FlowLiteral.Bool(true))
          )
        )
      case other => fail(s"Unexpected value $other")

  test("evaluates a call before 'with' once"):
    val statements = unwrap(Parser.parseProgramDef(flow("{start(5) with paused: true}"))).orderedFlows.last.statements
    val calls = statements.collect { case OrderedStmt.Let(OrderedBinding(_, c: OrderedValue.Call)) => c.callee }
    assertEquals(calls, List("start"))

  test("gives literals the field type and accepts literal key styles across lines"):
    atom("{t with \"left\": 3, paused = false}")._2 match
      case OrderedAtom.Struct(fields, _) => assertEquals(fields.head._2, OrderedAtom.Literal(FlowLiteral.Int64(3)))
      case other                         => fail(s"Unexpected value $other")
    unwrap(Parser.parseProgramDef(flow("{\n    t with\n    left: 3,\n    paused: false\n  }")))

  test("keeps 'with' available as a name"):
    val program = """struct Box
                    |  with: int
                    |flow f(with: Box) -> out: Box
                    |  out = {with with with: 2}
                    |flow g(with: int) -> out: Box
                    |  out = {with: with}
                    |""".stripMargin
    unwrap(Parser.parseProgramDef(program))

  test("reports invalid updates at the line of the expression"):
    assert(rejected("{t with stopped: true}").contains("Struct 'Timer' has no field 'stopped'"))
    assert(rejected("{t with left: 1, left: 2}").contains("Field 'left' is updated more than once"))
    assert(rejected("{t with left: n}").contains("Field 'left' has type long, found int. Convert with intToLong"))
    assert(rejected("{n with left: 1}").contains("'with' updates a struct, found int"))

  test("resolves updates in block tests and leaves other block tests as written"):
    val program = unwrap(Parser.parseProgramDef(
      prelude + """block age(t: Timer) -> long
                  |  Returns the time left.
                  |  test updated
                  |    t = {left: 1, paused: false}
                  |    expect age({t with left: 5}) == 5
                  |""".stripMargin))
    val List(TestStmt.Flow(setup), TestStmt.Expect(TestAssertion.Compare(FlowExpr.Call(_, _, args), _, rhs), _)) =
      program.blocks.head.tests.head.statements: @unchecked
    assertEquals(rhs, FlowExpr.Literal(FlowLiteral.Int32(5)))
    args.head match
      case FlowExpr.StructUpdate(_, _, _, struct) => assertEquals(struct.map(_.name), Some("Timer"))
      case other                                  => fail(s"Unexpected argument $other")
