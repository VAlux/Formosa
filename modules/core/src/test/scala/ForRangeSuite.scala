import lang.model.FormosaType.{Int32, Int64}
import lang.model.flow.Flow.FlowBinding
import lang.model.flow.{FlowExpr, FlowLiteral, FlowStmt, LoopSource}
import lang.parser.Parser
import testsupport.TestSupport.*
import versioning.Fingerprint.hash

class ForRangeSuite extends munit.FunSuite:
  private def parse(src: String) = unwrap(Parser.parseProgramDef(src.stripMargin))

  private def rejects(body: String, expected: String, line: Int, signature: String = "n: int, big: long"): Unit =
    val report = expectFailure(Parser.parseProgramDef(s"flow run($signature) -> out: int\n  var sum = 0\n$body\n  out = sum\n"))
    assert(render(report).contains(expected), render(report))
    assertEquals(report.diagnostics.head.source.map(_.line), Some(line))

  private def loop(range: String): FlowStmt.For =
    val program = parse(s"flow run(n: int, big: long) -> out: int\n  var sum = 0\n  for x in $range:\n    sum := sum + 1\n  out = sum\n")
    program.flows.head.statements match
      case List(FlowStmt.Let(FlowBinding("out", FlowExpr.Do(region)))) =>
        region.statements.collectFirst { case f: FlowStmt.For => f }.get
      case other => fail(s"Unexpected statements $other")

  test("reads bounds, updated variables and the type of the range"):
    val plain = loop("0..n")
    assertEquals((plain.name, plain.names, plain.tpe), ("x", List("sum"), Some(Int32)))
    assertEquals(plain.over, LoopSource.Range(FlowExpr.Literal(FlowLiteral.Int32(0)), FlowExpr.Var("n")))
    val wide = loop("-2..big")
    assertEquals(wide.over, LoopSource.Range(FlowExpr.Literal(FlowLiteral.Int64(-2)), FlowExpr.Var("big")))
    assertEquals(wide.tpe, Some(Int64))
    assertEquals(loop("n - 1 .. (n +\n    2) * 3").tpe, Some(Int32))

  test("bounds use constants, and the loop variable hides a constant in the body"):
    def source(range: String, item: String) =
      s"""const Rows = 5
         |const x = 9
         |
         |flow run() -> out: int
         |  var sum = 0
         |  for $item in $range:
         |    sum := sum + $item
         |  out = sum
         |""".stripMargin
    assertEquals(hash(parse(source("1..Rows", "x")).flows), hash(parse(source("1..5", "x")).flows))
    assertEquals(hash(parse(source("x..20", "x")).flows), hash(parse(source("9..20", "x")).flows))

  test("rejects bounds that are not whole numbers of one type"):
    rejects("  for x in 0..2.5:\n    sum := x", "A 'for' range needs int or long bounds, found double", 3)
    rejects("  for x in \"a\"..\"b\":\n    sum := 1", "needs int or long bounds, found string", 3)
    rejects("  for x in n..big:\n    sum := 1", "Both bounds of a 'for' range must have the same type", 3)
    rejects("  for x in 0..big:\n    sum := x", "Variable 'sum' has type int, found long", 4)

  test("rejects updates of the loop variable and reused variable names"):
    rejects("  for x in 0..n:\n    x := 2", "'x' is a loop variable and can't be updated", 4)
    rejects("  for sum in 0..n:\n    _ = sum", "'sum' is already declared with 'var'", 3)

  test("reports malformed headers and bodies on their line"):
    rejects("  for x in 0..n\n    sum := x", "Expected ':' at the end of the 'for' line", 3)
    for header <- List("0..", "..n", "") do
      rejects(s"  for x in $header:\n    sum := 1", "Expected a range such as", 3)
    rejects("  for x in n:\n    sum := 1", "'for' needs a range such as 0..10, a list or an array, found int", 3)
    rejects("  for x in 0..n:", "Expected an indented 'for' body", 3)
    rejects("  for x in 0..n:\n    yield x", "A 'for' statement cannot use 'yield'", 4)

  test("the loop variable ends with the loop"):
    val source = "flow run(n: int) -> out: int\n  var sum = 0\n  for x in 0..n:\n    sum := x\n  out = x\n"
    val program = parse(source)
    // Unknown names are reported during code generation, so 'x' must stay unresolved here.
    assert(program.orderedFlows.head.toString.contains("Atom(Var(x))"), program.orderedFlows.head.toString)

  test("a binding named for is still allowed"):
    assertEquals(parse("flow run(n: int) -> out: int\n  for = n\n  out = for\n").flows.head.statements.size, 2)
