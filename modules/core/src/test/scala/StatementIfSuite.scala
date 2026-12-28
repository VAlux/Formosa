import lang.model.flow.{FlowExpr, FlowLiteral, FlowStmt}
import lang.model.flow.Flow.FlowBinding
import lang.parser.Parser
import testsupport.TestSupport.*

class StatementIfSuite extends munit.FunSuite:
  private def region(body: String, output: String = "int"): List[FlowStmt] =
    unwrap(Parser.parseProgramDef(s"flow f(a: int, b: bool) -> out: $output\n$body")).flows.head.statements match
      case List(FlowStmt.Let(FlowBinding("out", FlowExpr.Do(region), _))) => region.statements
      case other                                                        => fail(s"Unexpected body $other")

  private def rejected(text: String): (Vector[Int], String) =
    val report = expectFailure(Parser.parseProgramDef(text))
    (report.diagnostics.flatMap(_.source.map(_.line)).distinct, render(report))

  test("a branch names only the outer variables it updates"):
    val statements = region(
      """  var x = 1
        |  var y = 2
        |  if b:
        |    var local = a
        |    local := local + 1
        |    y := local
        |  out = x + y""".stripMargin)
    statements.collectFirst { case b: FlowStmt.Branch => b } match
      case Some(FlowStmt.Branch(names, FlowExpr.Var("b"), yes, no)) =>
        assertEquals(names, List("y"))
        assertEquals(yes.statements.size, 3)
        assertEquals(no.statements, Nil)
      case other => fail(s"Unexpected statement $other")

  test("else if nests in the else branch"):
    val statements = region(
      """  var x = 1
        |  if a > 1:
        |    x := 2
        |  else if a < 0:
        |    x := 3
        |  else:
        |    x := 4
        |  out = x""".stripMargin)
    val nested = statements.collectFirst { case b: FlowStmt.Branch => b.no.statements }
    assert(nested.exists(_.head.isInstanceOf[FlowStmt.Branch]))

  test("keeps multi-line if expressions"):
    unwrap(Parser.parseProgramDef(
      """flow f(a: int) -> out: int
        |  out =
        |    if a > 1 then do:
        |      next = a + 1
        |      yield next
        |    else 0
        |""".stripMargin))

  test("gives a variable the output type and keeps the type of a variable"):
    val first = region("  var out = 0\n  if b:\n    out := 1", "long").collect { case FlowStmt.Let(b) => b.expr }
    assertEquals(first, List(FlowExpr.Literal(FlowLiteral.Int64(0))))
    val (lines, message) =
      rejected("flow f(b: bool, l: long) -> out: int\n  var x = 0\n  if b:\n    x := l\n  out = x\n")
    assertEquals(lines, Vector(4))
    assert(message.contains("Variable 'x' has type int, found long. Convert with intToLong or longToInt"), message)

  test("explains invalid statements in branches"):
    val (output, message) = rejected("flow f(b: bool) -> out: int\n  if b:\n    out = 1\n  else:\n    out = 2\n")
    assertEquals(output, Vector(3))
    assert(message.contains("Declare 'out' with 'var' before this block"), message)
    val (yielded, reason) = rejected("flow f(b: bool) -> out: int\n  if b:\n    yield 1\n  out = 1\n")
    assertEquals(yielded, Vector(3))
    assert(reason.contains("yield"), reason)
    assert(rejected("flow f(b: bool) -> out: int\n  if b:\n  out = 1\n")._2.contains("Expected an indented if branch"))

  test("continues expressions inside parentheses"):
    val program = unwrap(Parser.parseProgramDef(
      """flow g(a: int, b: int) -> out: int
        |  out = (a
        |    + b
        |
        |    // comment
        |    * 2)
        |flow f(a: int) -> out: int
        |  if (a > 1
        |    and a < 9):
        |    unused = a
        |  out = g(
        |    a,
        |    (if a > 1
        |      then 1
        |      else 2)
        |  )
        |  test several lines
        |    expect g(
        |      1,
        |      2
        |    ) == 5
        |""".stripMargin))
    assertEquals(program.flows.size, 2)

  test("reports errors at the physical line inside parentheses"):
    val (types, _) = rejected("flow f(a: int, l: long) -> out: int\n  first = a\n  out = (a\n    + a\n    + l)\n")
    assertEquals(types, Vector(5))
    val (syntax, message) = rejected("flow f(a: int) -> out: int\n  first = a\n  out = (a\n    + a\n    a)\n")
    assertEquals(syntax, Vector(5))
    assert(!message.exists(_ == '\u000b'), message)
    val (after, _) = rejected("flow f(a: int, l: long) -> out: int\n  first = (a\n\n    + a)\n  out = a + l\n")
    assertEquals(after, Vector(5))
    assertEquals(rejected("flow f(a: int) -> out: int\n  out = (a\n    + a\n")._1, Vector(2))
