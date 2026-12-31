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
      |flow firstOr<T>(items: list<T>, fallback: T) -> item: T
      |  item = if items.length > 0 then items[0] else fallback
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

  /** Types of the copies of `firstOr` that a flow uses. */
  private def copies(body: String): List[String] =
    val head = "flow run(names: list<string>, longs: list<long>, n: long, flag: bool) -> out: int\n"
    program(head + body + "\n  out = 1").flows.map(_.name).filter(_.startsWith("firstOr")).map(_.stripPrefix("firstOr"))

  test("a call finds the type from its arguments, then the context, then literals"):
    assertEquals(copies("  x = firstOr(names, \"none\")"), List("<string>"))
    assertEquals(copies("  x: long = firstOr([], 0)"), List("<long>"))
    assertEquals(copies("  x = firstOr(longs, 0)"), List("<long>"))
    assertEquals(copies("  x = firstOr([], 0)"), List("<int>"))
    assertEquals(copies("  x = firstOr([n], 0)"), List("<long>"))
    assertEquals(copies("  x = firstOr([1, 2], 2.5)"), List("<double>"))
    assertEquals(copies("  x = firstOr([[]], names)"), List("<list<string>>"))
    assertEquals(copies("  x = firstOr([], {x: 1, y: 2})"), List("<Point>"))
    assertEquals(copies("  x = firstOr([{first: n, second: names}], {first: 0, second: []})"),
      List("<Pair<long, list<string>>>"))
    assertEquals(copies("  x = firstOr([firstOr(names, \"a\")], firstOr([], \"b\"))"), List("<string>"))

  test("a call must show every type"):
    def call(body: String) = errors(s"flow run(names: list<string>) -> out: int\n  $body\n  out = 1")
    assertEquals(
      call("x = firstOr([], [])"),
      List("Can't tell which type 'T' of 'firstOr' is. Write it on the binding, such as x: list<int> = ..." -> 2)
    )
    assertEquals(
      call("x = firstOr(names, 1)").map(_._1.takeWhile(_ != '.')),
      List("Expected string for 'fallback' of 'firstOr', found int")
    )
    assertEquals(call("x = firstOr(names)"), List("'firstOr' needs 2 arguments, found 1" -> 2))
    assertEquals(call("x = firstOr(missing, 1)"), List("Unknown name 'missing'" -> 2))
    assertEquals(call("x = firstOr(1, names)").map(_._2), List(2))
    val size = "flow size<T>(items: list<T>) -> n: int\n  n = items.length\n\n"
    assertEquals(
      errors(size + "flow run() -> out: int\n  out = size([])"),
      List("Can't tell which type 'T' of 'size' is. Write the type of the value, such as list<int>[]" -> 5)
    )

  test("a value of type T can only be moved around"):
    def body(text: String) = errors(s"flow run<T>(x: T, xs: list<T>) -> out: int\n  $text")
    assertEquals(body("out = x.name"), List("'T' can be any type, so it has no field 'name'" -> 2))
    assertEquals(body("out = x[0]"), List("'T' can be any type, so it has no items" -> 2))
    assertEquals(body("var n = 0\n  for y in x:\n    n := 1\n  out = n").map(_._1),
      List("'T' can be any type, so it has no items"))
    assertEquals(body("y = {x with name: 1}\n  out = 1"), List("'T' can be any type, so it has no fields" -> 2))
    assertEquals(body("out = x.map(y => y).length"), List("'T' can be any type, so it isn't a list" -> 2))
    assertEquals(body("out =\n    x match\n      case 1: 1\n      default: 2").map(_._1),
      List("'T' can be any type, so 'match' has no cases for it"))
    assertEquals(body("ys: list<T> = xs + [x]\n  held: Pair<T, int> = {first: x, second: 1}\n  out = ys.length"), Nil)

  test("generic flows can call each other with their own types"):
    val source =
      """flow wrap<T, U>(x: T, y: U) -> out: Pair<U, T>
        |  out = {first: y, second: x}
        |
        |flow twice<T>(x: T) -> out: Pair<list<T>, Pair<T, T>>
        |  out = {first: [x], second: wrap(x, x)}
        |
        |flow run(n: int) -> out: int
        |  out = twice(n).second.first + wrap("a", n).first
        |"""
    assertEquals(
      program(source).flows.map(_.name).sorted,
      List("run", "twice<int>", "wrap<int, int>", "wrap<string, int>")
    )

  test("rules for generic flows"):
    def one(source: String) = errors(source)
    assertEquals(one("flow Main<T>() -> unit\n  _ = unit"), List("Main can't have type parameters" -> 1))
    assertEquals(
      one("builtin show<T>(x: T) -> out: string\n  @effects log.write"),
      List("Only a flow or struct can have type parameters" -> 1)
    )
    assertEquals(
      one("flow same<T>(x: T, n: int) -> out: int\n  @ensures result == n\n  out = n"),
      List("A generic flow can't have contracts yet" -> 2)
    )
    assertEquals(
      one("flow bad<Point>(x: Point) -> out: Point\n  out = x"),
      List("Type parameter 'Point' has the same name as another declaration" -> 1)
    )
    assertEquals(
      one("flow again<T>(x: T) -> out: T\n  out = again(x)"),
      List("Recursive calls to flow 'again' are unsupported" -> 2)
    )
    assertEquals(
      one("flow a<T>(x: T) -> out: T\n  out = b(x)\n\nflow b<T>(x: T) -> out: T\n  out = a(x)").map(_._1),
      List("Flows can't call each other in a cycle: a -> b -> a")
    )
    assertEquals(
      one("flow quiet<T>(x: T) -> out: T\n  @effects io.read\n  out = x").map(_._1),
      List("Flow 'quiet' declared @effects {io.read} do not match inferred effects {<pure>}")
    )

  test("copies are limited"):
    val chain = (1 to 14).map { i =>
      s"flow f$i<T>(x: T) -> n: int\n  n = f${i + 1}([x]) + f${i + 1}({items: [x]})\n"
    }
    val source = chain.mkString("\n") + "\nflow f15<T>(x: T) -> n: int\n  n = 1\n\nflow run() -> n: int\n  n = f1(1)"
    val found = errors(source).map(_._1)
    assertEquals(found, List("'f14' needs more than 10000 copies for different types"))

  test("a contracted flow can call a generic one"):
    program(
      """flow pick(n: int) -> out: int
        |  @ensures result == n
        |  out = firstOr([], n)
        |"""
    )

  test("the original declarations stay available"):
    val source = program("flow run() -> out: int\n  out = firstOr([], 1)").source
    assertEquals(source.flows.map(_.name), List("firstOr", "run"))
    assertEquals(source.structs.map(s => s.name -> s.params).head, "Pair" -> List("A", "B"))
