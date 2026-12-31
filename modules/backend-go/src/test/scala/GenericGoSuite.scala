import _root_.backend.go.GoBackend
import entrypoint.Core
import lang.compiler.{StructuredFlowGoGenerator, TestRunner}
import lang.parser.Parser
import testsupport.TestSupport.*

import java.nio.file.{Files, Path}

/** Generic code runs the same as concrete code. */
class GenericGoSuite extends munit.FunSuite:
  private def run(files: (String, String)*)(using munit.Location): Unit =
    val dir = Files.createTempDirectory("formosa-generic-")
    files.foreach((name, text) => Files.writeString(dir.resolve(name), text.stripMargin))
    val main: Path = dir.resolve(files.head._1)
    unwrap(TestRunner.run(Core(GoBackend))(unwrap(Parser.parseProgramDef(main))))

  test("builds, compares and encodes generic structs"):
    run("main.fz" ->
      """struct Pair<A, B>
        |  first: A
        |  second: B
        |
        |struct Labeled
        |  @derives json as encode, decode
        |  label: string
        |  size: Pair<int, string>
        |
        |flow pair(n: int) -> out: Pair<Pair<int, int>, list<string>>
        |  out = {first: {first: n, second: 2}, second: ["a", f"{n}"]}
        |
        |  test compares nested values
        |    expect pair(1) == {first: {first: 1, second: 2}, second: ["a", "1"]}
        |    expect pair(1) != pair(2)
        |    p = {first: 1, second: "x"}
        |    expect list<Pair<int, string>>[p] == [{first: 1, second: "x"}]
        |    expect {p with second: "y"} == {first: 1, second: "y"}
        |
        |flow text(value: Labeled) -> out: string
        |  out = encode(value)
        |
        |  test keeps its shape in json
        |    value: Labeled = {label: "a", size: {first: 3, second: "b"}}
        |    expect text(value) == "{\"label\":\"a\",\"size\":{\"first\":3,\"second\":\"b\"}}"
        |    expect decode(text(value)).value == value
        |""")

  test("a generic flow gives the same Go as a copy written by hand"):
    val body = "  item = if items.length > 0 then items[items.length - 1] else fallback"
    val types = List("int", "string", "Point")
    val copies = types.map(t => s"flow last_$t(items: list<$t>, fallback: $t) -> item: $t\n$body\n")
    def uses(name: String => String) =
      types.map(t => s"flow use$t(items: list<$t>, x: $t) -> item: $t\n  item = ${name(t)}(items, x)\n")
    val point = "struct Point\n  x: int\n\n"
    val generic = s"flow last<T>(items: list<T>, fallback: T) -> item: T\n$body\n"
    def go(flows: List[String], names: List[String]): List[String] =
      val program = unwrap(Parser.parseProgramDef(point + flows.mkString("\n")))
      val ordered = program.orderedFlows.map(f => f.name -> f).toMap
      names.map(n => StructuredFlowGoGenerator.renderFlow(ordered(n), Map.empty, Map.empty, ordered, program.structs))
    assertEquals(
      go(generic :: uses(_ => "last"), types.map(t => s"last<$t>") ++ types.map(t => s"use$t")),
      go(copies ++ uses(t => s"last_$t"), types.map(t => s"last_$t") ++ types.map(t => s"use$t"))
    )

  test("runs generic flows and their tests, also from a module"):
    run(
      "main.fz" ->
        """@import lists.fz
          |
          |flow names(xs: list<string>) -> out: string
          |  out = lists.firstOr(xs, "none") + lists.firstOr(["b"], "c")
          |
          |  test uses the library
          |    expect names([]) == "noneb"
          |    expect lists.firstOr([], 3) == 3
          |""",
      "lists.fz" ->
        """@module lists
          |
          |struct Pair<A, B>
          |  first: A
          |  second: B
          |
          |private flow pick<T>(found: bool, a: list<T>, b: T) -> out: T
          |  out = if found then a[0] else b
          |
          |flow firstOr<T>(items: list<T>, fallback: T) -> item: T
          |  item = pick(items.length > 0, items, fallback)
          |
          |  test each test picks its types
          |    expect firstOr([1, 2], 0) == 1
          |    expect firstOr([], "a") == "a"
          |    p: Pair<int, string> = {first: 1, second: "x"}
          |    expect firstOr([p], p) == p
          |"""
    )

  test("a failing test of a generic flow is reported"):
    val program = unwrap(Parser.parseProgramDef(
      """flow same<T>(x: T) -> out: T
        |  out = x
        |
        |  test fails
        |    expect same(1) == 2
        |""".stripMargin
    ))
    val message = render(expectFailure(TestRunner.run(Core(GoBackend))(program)))
    assert(message.contains("Flow tests failed for 'same'"), message)
    assert(message.contains("actual   1"), message)

  test("operators on a type parameter match those of concrete types"):
    run("main.fz" ->
      """flow largest<T>(items: list<T>, start: T) -> best: T
        |  best = items.fold(start, (best, x) => if x > best then x else best)
        |
        |flow quotient<T>(a: T, b: T) -> r: T
        |  r = a / b
        |
        |flow half<T>(a: T) -> r: T
        |  r = a * (1 / 2) + 3
        |
        |flow ints(a: int, b: int) -> r: int
        |  r = quotient(a, b)
        |
        |flow plainInts(a: int, b: int) -> r: int
        |  r = a / b
        |
        |flow floats(a: float, b: float) -> r: float
        |  r = quotient(a, b)
        |
        |flow plainFloats(a: float, b: float) -> r: float
        |  r = a / b
        |
        |  test matches
        |    expect largest([1, 5, 3], 0) == 5
        |    expect largest([1.5, 0.5], 0) == 1.5
        |    expect largest(["b", "c"], "a") == "c"
        |    expect ints(7, 2) == 3
        |    expect ints(7, 0) == plainInts(7, 0)
        |    expect floats(7, 2) == 3.5
        |    expect floats(7, 0) == plainFloats(7, 0)
        |    expect half(4) == 3
        |    expect half(4.0) == 5.0
        |"""
    )

  test("functions use the values around them"):
    run("main.fz" ->
      """flow count<T>(items: list<T>, wanted: (T) -> bool) -> total: int
        |  limit = 100
        |  var total = 0
        |  for x in items:
        |    if wanted(x):
        |      total := total + 1
        |  _ = limit
        |
        |flow swap(a: int, b: int, f: (int, int) -> int) -> out: int
        |  out = f(b, a)
        |
        |flow both(a: int, f: (int) -> int, g: (int) -> int) -> out: int
        |  out = f(a) * 100 + g(a)
        |
        |flow over<T>(items: list<T>, wanted: (T) -> bool, other: T) -> total: int
        |  x = 1
        |  total = count(items, item => wanted(item) and wanted(other)) + x
        |
        |flow always(f: () -> int) -> out: int
        |  out = f()
        |
        |flow seven() -> out: int
        |  out = 7
        |
        |flow label(items: list<double>, scale: (double) -> double) -> out: string
        |  out = f"{items.map(x => scale(x)).fold(0.0, (a, b) => a + b)}"
        |
        |struct Point
        |  x: int
        |  y: int
        |
        |flow repeated<T>(items: list<T>, least: int) -> total: int
        |  total = count(items, x => count(items, y => y == x) > least)
        |
        |flow limits(xs: list<int>, limit: int) -> out: int
        |  var sum = 0
        |  for x in xs:
        |    sum := sum + count(xs, item => item > limit) * 10 + count(xs, y => y == x)
        |  out = sum
        |
        |  test uses its own limit and the loop variable
        |    expect limits([1, 2, 3], 1) == 63
        |
        |  test inputs keep their order
        |    expect swap(1, 10, (a, b) => a - b) == 9
        |    expect swap(1, 10, (b, a) => a - b) == -9
        |
        |  test several functions
        |    n = 3
        |    expect both(2, x => x + n, x => x * n) == 506
        |    expect both(2, x => { x } , x => x) == 202
        |    expect always(seven) == 7
        |
        |  test functions pass through
        |    x = 2
        |    expect over([1, 2, 3], item => item > x, 9) == 2
        |    expect over([1, 2, 3], total => total > x, 0) == 1
        |
        |  test nested functions
        |    expect repeated([1, 2, 1, 3, 3, 3], 1) == 5
        |    expect repeated(["a", "b"], 0) == 2
        |    base = {x: 2, y: 3}
        |    expect both(1, x => both(x + base.x, y => y * x, y => base.y), x => x) == 30301
        |
        |  test literals take the type of the input
        |    expect label([1, 2.5], x => x * 2) == "7"
        |""".replace("x => { x } ", "x => (x)")
    )

  test("a test can't pass a printing function to a pure flow"):
    val program = unwrap(Parser.parseProgramDef(
      """builtin say(text: string) -> unit
        |  @effects io.print
        |  func say(text string) { println(text) }
        |
        |flow loud(n: int) -> out: bool
        |  say("x")
        |  out = true
        |
        |flow count<T>(items: list<T>, wanted: (T) -> bool) -> total: int
        |  total = items.filter(x => wanted(x)).length
        |
        |  test prints
        |    expect count([1], loud) == 1
        |""".stripMargin
    ))
    val message = render(expectFailure(TestRunner.run(Core(GoBackend))(program)))
    assert(message.contains("reached effectful flow"), message)

  test("names of inputs in a copy don't hide flows"):
    run("main.fz" ->
      """flow ap<A, B>(x: A, f: (A) -> B) -> r: B
        |  r = f(x)
        |
        |flow x_1(v: int) -> r: int
        |  r = v + 1
        |
        |flow both() -> r: int
        |  r = ap(3, x => x_1(x) + x_1(x))
        |
        |  test calls the flow
        |    expect both() == 8
        |""")

  test("long type names still give files that can be written"):
    val long = "ApplicationConfigurationForEveryEnvironment"
    run("main.fz" ->
      s"""struct Pair<A, B>
         |  a: A
         |  b: B
         |
         |struct $long
         |  a: int
         |
         |flow pair<A, B>(a: A, b: B) -> r: Pair<A, B>
         |  r = {a: a, b: b}
         |
         |flow nested(n: int) -> r: int
         |  c: $long = {a: n}
         |  one = pair(c, c)
         |  two = pair(one, one)
         |  three = pair(two, two)
         |  four = pair(two, 1)
         |  r = three.b.a.b.a + four.a.a.a.a
         |
         |  test reads through every level
         |    expect nested(4) == 8
         |""")
