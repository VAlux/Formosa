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
