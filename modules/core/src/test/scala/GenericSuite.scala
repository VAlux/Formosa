import lang.ProgramDef
import lang.parser.Parser
import testsupport.TestSupport.*

/** Type parameters of structs and flows. */
class GenericSuite extends munit.FunSuite:
  private val declarations =
    """struct Pair<A, B>
      |  first: A
      |  second: B
      |
      |struct Box<T>
      |  items: list<T>
      |
      |struct Point
      |  x: int
      |  y: int
      |
      |const Limit = 3
      |
      |""".stripMargin

  private val offset = declarations.linesIterator.size

  private def errors(source: String): List[(String, Int)] =
    Parser.parseProgramDef(declarations + source.stripMargin + "\n") match
      case Right(_)     => Nil
      case Left(report) => report.diagnostics.toList.map(d => d.message -> d.source.fold(0)(_.line - offset))

  private def program(source: String)(using munit.Location): ProgramDef =
    unwrap(Parser.parseProgramDef(declarations + source.stripMargin + "\n"))

  private def structs(source: String): List[String] = program(source).structs.map(_.name).sorted

  test("a written type fills the parameters of a struct"):
    val names = structs(
      """flow run(n: long) -> out: string
        |  p: Pair<int, string> = {first: 1, second: "a"}
        |  q = {p with first: 2}
        |  ps: list<Pair<int, string>> = [p, q, {first: 3, second: "c"}]
        |  wide: Pair<long, list<int>> = {first: 1, second: []}
        |  out = ps[0].second + f"{q.first + 1} {wide.first + n}"
        |"""
    )
    assertEquals(names, List("Pair<int, string>", "Pair<long, list<int>>", "Point"))

  test("a literal without a type shows the parameters"):
    val names = structs(
      """flow run(n: long, xs: list<string>) -> out: long
        |  p = {first: 1, second: "a"}
        |  nested = {first: n, second: {first: p, second: xs}}
        |  box = {items: [n]}
        |  out = nested.first + box.items[0]
        |"""
    )
    assertEquals(
      names,
      List(
        "Box<long>", "Pair<Pair<int, string>, list<string>>", "Pair<int, string>",
        "Pair<long, Pair<Pair<int, string>, list<string>>>", "Point"
      )
    )

  test("a generic struct can hold another one"):
    val source =
      """struct Tree<T>
        |  top: Pair<T, Box<T>>
        |
        |flow run(t: Tree<int>) -> out: int
        |  out = t.top.first + t.top.second.items.length
        |"""
    assertEquals(structs(source), List("Box<int>", "Pair<int, Box<int>>", "Point", "Tree<int>"))

  test("a literal must show every parameter"):
    assertEquals(
      errors("flow run() -> out: int\n  b = {items: []}\n  out = b.items.length"),
      List("Can't tell which type 'T' of 'Box' is. Write the type, such as x: Box<int> = {...}" -> 2)
    )

  test("fields of a generic struct are checked"):
    val head = "flow run(p: Pair<int, string>) -> out: int\n"
    assertEquals(errors(head + "  out = p.second"), List("Output 'out' has type int, found string" -> 2))
    assertEquals(errors(head + "  out = p.third"), List("Struct 'Pair<int, string>' has no field 'third'" -> 2))
    assertEquals(
      errors(head + "  q = {p with second: 1.5}\n  out = q.first").map(_._1.takeWhile(_ != '.')),
      List("Field 'second' has type string, found double")
    )
    assertEquals(
      errors(head + "  q: Pair<long, string> = p\n  out = 1"),
      List("'q' has type Pair<long, string>, found Pair<int, string>" -> 2)
    )

  test("a generic struct needs all its types"):
    def uses(tpe: String) = errors(s"flow run(p: $tpe) -> out: int\n  out = 1")
    assertEquals(uses("Pair"), List("'Pair' needs 2 types, such as Pair<A, B>" -> 1))
    assertEquals(uses("list<Box>"), List("'Box' needs 1 type, such as Box<T>" -> 1))
    assertEquals(uses("Pair<int>"), List("'Pair' needs 2 types, found 1" -> 1))
    assertEquals(uses("Point<int>"), List("'Point' has no type parameters" -> 1))
    assertEquals(uses("Pair<int, unit>"), List("A type argument can't be unit" -> 1))
    assertEquals(uses("Pair<int, Missing>"), List("Unknown type 'Pair<int, Missing>' in flow 'run'" -> 1))
    assertEquals(
      errors("flow run() -> out: int\n  p: Pair<int> = {first: 1, second: 2}\n  out = p.first"),
      List("'Pair' needs 2 types, found 1" -> 2)
    )

  test("the parameters of a struct have to be clear names"):
    def header(params: String, body: String = "  value: int") = errors(s"struct Bad<$params>\n$body")
    assertEquals(header("a"), List("Type parameter 'a' must start with a capital letter" -> 1))
    assertEquals(header("A, A"), List("Type parameter 'A' appears more than once" -> 1))
    assertEquals(header("Point"), List("Type parameter 'Point' has the same name as another declaration" -> 1))
    assertEquals(header("Limit"), List("Type parameter 'Limit' has the same name as another declaration" -> 1))
    assertEquals(
      header("T", "  @derives json as encode\n  value: T"),
      List("A generic struct can't derive json" -> 2)
    )
    assertEquals(header("T", "  next: T<int>"), List("'T' is a type parameter, so it takes no types" -> 1))

  test("a struct can't contain itself through a type argument"):
    assertEquals(
      errors("struct Loop\n  box: Box<Loop>"),
      List("Struct 'Loop' contains itself: Loop -> Loop" -> 1)
    )

  test("equality looks inside type arguments"):
    def same(tpe: String) = errors(s"flow run(a: $tpe, b: $tpe) -> out: bool\n  out = a == b")
    assertEquals(same("Pair<int, Box<Point>>"), Nil)
    assertEquals(
      same("Pair<int, bytes>"),
      List("Operator '==' can't compare Pair<int, bytes>, because it holds bytes" -> 2)
    )

  test("reports two names that would be equal in Go"):
    val source = "struct Pair_int_int\n  x: int\n\nflow run(p: Pair<int, int>, q: Pair_int_int) -> out: int\n  out = p.first"
    assertEquals(
      errors(source).map(_._1),
      List("'Pair<int, int>' and 'Pair_int_int' have the same name in generated code")
    )
