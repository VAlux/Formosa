import lang.model.FormosaType.{Int32, Int64, ListOf}
import lang.model.OrderedStmt
import lang.model.flow.{FlowExpr, FlowStmt}
import lang.parser.Parser
import testsupport.TestSupport.*
import versioning.Fingerprint.hash

class ListSuite extends munit.FunSuite:
  private def parse(src: String) = unwrap(Parser.parseProgramDef(src.stripMargin))

  private def rejects(body: String, expected: String, line: Option[Int] = Some(2), output: String = "int"): Unit =
    val signature = "flow run(xs: list<int>, n: int, big: long, pair: [int: 2], text: string)"
    val report = expectFailure(Parser.parseProgramDef(s"$signature -> out: $output\n$body\n"))
    assert(render(report).contains(expected), render(report))
    line.foreach(n => assertEquals(report.diagnostics.head.source.map(_.line), Some(n)))

  test("parses list types in ports and struct fields"):
    val program = parse(
      """struct Game
        |  trail: list<[int: 2]>
        |
        |flow copy(xs: list<int>) -> list<int>
        |  copy = xs
        |
        |  test three
        |    expect copy([3, 1]) == [3, 1]
        |
        |flow rows(xs: list< list<long> >, list: int) -> list<long>
        |  rows = if list < 3 then xs[list] else []
        |"""
    )
    assertEquals(program.structs.head.fields.head.tpe.render, "list<[int: 2]>")
    assertEquals(program.flows.head.output.tpe, ListOf(Int32))
    assertEquals(program.flows.last.inputs.head.tpe, ListOf(ListOf(Int64)))

  test("a literal takes its list type from its context or its own type"):
    def output(body: String) =
      parse(s"flow run(xs: list<long>) -> out: list<long>\n  $body\n").orderedFlows.head.statements.toString
    val expected = "Array(List(Literal(Int64(1)), Literal(Int64(2))),list<long>)"
    for body <- List("out = [1, 2]", "out = list<long>[1, 2]", "out = xs + [1, 2]", "out = [1, 2] + xs") do
      assert(output(body).contains(expected), output(body))

  test("list functions keep the source form and become loops"):
    val program = parse(
      """flow run(xs: list<int>) -> out: int
        |  out = xs.map(x => x + 1).fold(0, (sum, x) => sum + x)
        |"""
    )
    val shown = program.flows.head.statements.collectFirst { case FlowStmt.Let(b) => b.expr }.get match
      case FlowExpr.Method(target: FlowExpr.Method, "fold", _, _, result) => (target.result, result)
      case other                                                          => fail(s"Unexpected expression $other")
    assertEquals(shown, (Some(ListOf(Int32)), Some(Int32)))
    assertEquals(program.orderedFlows.head.statements.count(_.isInstanceOf[OrderedStmt.Repeat]), 2)

  test("sortBy keeps the list type and collects its keys in one loop"):
    val program = parse(
      """struct Entry
        |  name: string
        |  score: int
        |
        |flow ranked(entries: list<Entry>) -> out: list<Entry>
        |  out = entries.sortBy(e => e.name).sortBy(e => -e.score)
        |"""
    )
    val statements = program.orderedFlows.head.statements
    assertEquals(statements.count(_.isInstanceOf[OrderedStmt.Repeat]), 2)
    assert(statements.last.toString.contains("Sorted("), statements.last.toString)
    val message = "The function in 'sortBy' must give a number or string, found"
    rejects("  out = xs.sortBy(x => x > 1)", s"$message bool", output = "list<int>")
    rejects("  out = xs.sortBy(x => pair)", s"$message [int: 2]", output = "list<int>")
    rejects("  out = xs.sortBy(x => x)[0] + text", "found int and string")
    rejects("  out = xs.sortBy(n)", "'sortBy' needs a function such as 'x => ...'", output = "list<int>")
    rejects("  out = xs.sortBy()", "'sortBy' needs one argument, found 0 argument(s)", output = "list<int>")

  test("function parameters hide constants and outer names"):
    def source(name: String) =
      s"const x = 9\n\nflow run(xs: list<int>) -> out: list<int>\n  out = xs.map($name => $name + 1)\n"
    val statements = parse(source("x")).orderedFlows.head.statements.toString
    assert(!statements.contains("Int32(9)"), statements)
    assertNotEquals(hash(parse(source("x")).flows), hash(parse(source("_").replace("_ + 1", "x + 1")).flows))

  test("rejects items and functions of the wrong type"):
    rejects("  out = xs + [text]", "A list<int> can't hold string", output = "list<int>")
    rejects("  out = xs + [big]", "Convert with intToLong or longToInt", output = "list<int>")
    rejects("  out = xs + n", "Put a single item in brackets to join it to a list", output = "list<int>")
    rejects("  out = (pair + pair)[0]", "An array has a fixed size")
    rejects("  out = xs.filter(x => x + 1)", "Expected bool, but '+' gives int", output = "list<int>")
    rejects("  out = xs.filter(x => x)", "The function in 'filter' must give bool, found int", output = "list<int>")
    rejects("  out = xs.fold(big, (sum, x) => x).length", "'fold' starts with long, but its function gives int")
    rejects("  out = list<Missing>[].length", "Unknown type 'Missing' in a list literal")
    rejects("  out = list<unit>[].length", "A list can't hold unit values")
    rejects(
      "  out = pair",
      "has type list<int>, found [int: 2]. An array has a fixed size. Write list<int>[...]",
      output = "list<int>"
    )
    rejects("  var ys = []\n  out = n", "Write the type of the empty list 'ys', such as list<int>[]")
    rejects("  out = xs", "Output 'out' has type int, found list<int>", None)

  test("rejects malformed calls of list functions"):
    rejects("  out = xs.sort()", "Unknown list function 'sort'. Lists have length, map, filter, fold, sortBy, take, drop")
    rejects("  out = xs.size", "list<int> has no field 'size'", None)
    rejects("  out = n.take(1)", "'take' needs a list, found int")
    rejects("  out = xs.map(n).length", "'map' needs a function such as 'x => ...'")
    rejects("  out = xs.fold((sum, x) => x)", "'fold' needs a first value and a function, found 1 argument(s)")
    rejects("  out = xs.fold(0, (x, x) => x)", "'fold' uses the name 'x' twice")
    rejects("  out = xs.take(big).length", "'take' needs an int, found long")
    rejects("  out = [n].map(x => x + 1, x => x).length", "'map' needs one argument, found 2 argument(s)")

  test("reports unknown callees and effects inside functions"):
    rejects("  out = xs.map(x => missing(x)).length", "Unknown static asset, builtin, generated callable, or flow 'missing'")
    val program = parse(
      """builtin load(id: int) -> string
        |  @effects fs.read
        |
        |flow all(ids: list<int>) -> out: list<string>
        |  out = ids.map(id => load(id))
        |"""
    )
    assertEquals(program.flows.head.inferredEffects, Set("fs.read"))
