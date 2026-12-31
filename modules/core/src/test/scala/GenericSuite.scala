import lang.model.EffectSet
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
    assertEquals(copies("  x = firstOr([1.5], 0)"), List("<double>"))
    assertEquals(copies("  x = firstOr(longs, [1, 2].fold(0, (a, b) => a))"), List("<long>"))
    assertEquals(copies("  x = firstOr([[]], names)"), List("<list<string>>"))
    assertEquals(copies("  x = firstOr([], {x: 1, y: 2})"), List("<Point>"))
    assertEquals(copies("  x = firstOr([{first: n, second: names}], {first: 0, second: []})"),
      List("<Pair<long, list<string>>>"))
    assertEquals(copies("  x = firstOr([{first: 0, second: []}], {first: n, second: names})"),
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
    assertEquals(found, List("'f14' needs more than 10000 copies for different types or functions"))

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

  // Operators on type parameters.

  private val ordered =
    """struct Blob
      |  data: bytes
      |
      |flow largest<T>(items: list<T>, start: T) -> best: T
      |  best = items.fold(start, (best, x) => if x > best then x else best)
      |
      |flow top<T>(items: list<T>, start: T) -> r: T
      |  r = largest(items, start)
      |
      |flow peak<T>(items: list<T>, start: T) -> r: T
      |  r = top(items, start)
      |
      |flow same<T>(a: T, b: T) -> r: bool
      |  r = a == b
      |
      |flow sameLists<T>(a: T, b: T) -> r: bool
      |  held: Pair<list<T>, int> = {first: [a], second: 1}
      |  r = held == {first: [b], second: 1}
      |
      |flow rest<T>(a: T, b: T) -> r: T
      |  r = a % b
      |
      |flow text<T>(x: T) -> r: string
      |  r = f"{x}"
      |
      |flow sorted<T>(xs: list<T>) -> r: list<T>
      |  r = xs.sortBy(x => x)
      |
      |flow minus<T>(x: T) -> r: T
      |  r = -x
      |
      |flow next<T>(x: T) -> r: T
      |  r = x + 1
      |
      |flow zero<T>(xs: list<T>) -> r: T
      |  r = 1 - 1
      |
      |flow several<T>(a: T, b: T) -> r: bool
      |  r = a + b > a and a < b
      |
      |""".stripMargin

  /** Errors of calls with a point, a struct with bytes, and ordinary values in scope. */
  private def calls(line: String): List[String] =
    val inputs = "p: Point, blob: Blob, xs: list<int>, names: list<string>, d: double, n: int"
    errors(s"${ordered}flow run($inputs) -> out: int\n  x = $line\n  out = 1").map(_._1)

  test("operators on a type parameter are checked at the call"):
    val fine = List(
      "largest(xs, 0)", "largest(names, \"\")", "top(names, \"\")", "peak(xs, 1)", "same(p, p)", "same(xs, [1])",
      "sameLists(p, p)", "rest(n, 2)", "text(n)", "text(true)", "text(names[0])", "sorted(xs)", "minus(n)",
      "minus(d)", "next(n)", "next(d)", "zero(xs)", "several(n, 1)"
    )
    fine.foreach(line => assertEquals(calls(line), Nil, line))

  test("a type that lacks an operator is reported"):
    val wrong = List(
      "largest([p], p)" -> "'largest' uses '>' on T, but Point doesn't support it",
      "top([p], p)" -> "'top' uses '>' on T through 'largest', but Point doesn't support it",
      "peak([p], p)" -> "'peak' uses '>' on T through 'largest', but Point doesn't support it",
      "same(blob, blob)" -> "'same' uses '==' on T, but Blob doesn't support it",
      "sameLists(blob, blob)" ->
        "'sameLists' uses '==' on Pair<list<T>, int>, but Pair<list<Blob>, int> doesn't support it",
      "rest(d, 2)" -> "'rest' uses '%' on T, but double doesn't support it",
      "text(p)" -> "'text' uses 'f\"...\"' on T, but Point doesn't support it",
      "sorted([p])" -> "'sorted' uses 'sortBy' on T, but Point doesn't support it",
      "minus(names[0])" -> "'minus' uses '-' on T, but string doesn't support it",
      "next(names[0])" -> "'next' uses a whole number as T, but string can't hold it",
      "zero(names)" -> "'zero' uses '-' on T, but string doesn't support it",
      "several(p, p)" -> "'several' uses '>' on T, but Point doesn't support it"
    )
    wrong.foreach((line, message) => assertEquals(calls(line), List(message), line))

  test("needs are checked in tests and at the place of the call"):
    assertEquals(
      errors(
        ordered + "flow run(p: Point) -> out: Point\n  out = largest([p], p)\n\n" +
          "  test compares\n    expect minus(\"a\") == \"a\""
      ).map(_._1),
      List(
        "'largest' uses '>' on T, but Point doesn't support it",
        "Test 'compares': 'minus' uses '-' on T, but string doesn't support it"
      )
    )

  test("a generic flow reports what no type can give"):
    def body(text: String) = errors(s"${ordered}flow run<T>(x: T, xs: list<T>) -> out: T\n  $text").map(_._1)
    assertEquals(body("out = x + 5000000000"), List("Both sides of '+' must have the same type, found T and long"))
    assertEquals(body("out = x + 1.5"), List("Both sides of '+' must have the same type, found T and double"))
    assertEquals(body("out = \"a\"").size, 1)
    assertEquals(body("y = largest([xs], xs)\n  out = x"),
      List("'largest' uses '>' on T, but list<T> doesn't support it"))
    assertEquals(body("var total: T = 0\n  for y in xs:\n    total := total + y * 2\n  out = total"), Nil)
    assertEquals(body("var out = 0\n  for y in xs:\n    out := out + y\n  _ = xs"), Nil)

  test("needs have a short form"):
    val source = program(ordered + "flow run() -> out: int\n  out = 1").source
    def shown(name: String) = lang.types.Need.render(source.needs.getOrElse(name, Nil))
    assertEquals(shown("several"), "T: >, +, <")
    assertEquals(shown("top"), "T: >")
    assertEquals(shown("next"), "T: +, whole numbers")
    assertEquals(shown("sameLists"), "Pair<list<T>, int>: ==")
    assertEquals(shown("firstOr"), "")

  test("a type parameter can't become unit"):
    val source = "builtin log(x: int) -> unit\n  @effects log.write\n  func log(x int) {}\n\n" +
      "flow run() -> out: int\n  @effects log.write\n  x = firstOr([], log(1))\n  out = 1"
    assertEquals(errors(source).map(_._1), List("'firstOr' can't use unit as 'T'"))

  // Functions as inputs.

  private val functions =
    """builtin say(text: string) -> unit
      |  @effects io.print
      |  func say(text string) { println(text) }
      |
      |flow isEven(n: int) -> out: bool
      |  out = n % 2 == 0
      |
      |flow count<T>(items: list<T>, wanted: (T) -> bool) -> total: int
      |  total = items.filter(x => wanted(x)).length
      |
      |flow countAll<T>(items: list<T>, wanted: (T) -> bool) -> total: int
      |  total = count(items, wanted) + count(items, x => not wanted(x))
      |
      |flow apply<A, B>(value: A, f: (A) -> B) -> result: B
      |  result = f(value)
      |
      |flow reduce<T, R>(items: list<T>, start: R, f: (R, T) -> R) -> result: R
      |  result = items.fold(start, (total, x) => f(total, x))
      |
      |flow twice(n: int, f: (int) -> int) -> result: int
      |  result = f(f(n))
      |
      |flow each<T>(items: list<T>, step: (T) -> unit) -> unit
      |  for x in items:
      |    step(x)
      |
      |flow same<T>(x: T) -> out: T
      |  out = x
      |
      |""".stripMargin

  private def copiesOf(name: String, body: String): List[String] =
    program(s"${functions}flow run(xs: list<int>, names: list<string>, n: long) -> out: int\n$body\n  out = 1")
      .flows.map(_.name).filter(_.startsWith(name))

  test("a flow accepts a function"):
    assertEquals(copiesOf("count<", "  a = count(xs, x => x > 1)"), List("count<int>#1"))
    assertEquals(copiesOf("count<", "  a = count(xs, isEven)"), List("count<int>#1"))
    assertEquals(copiesOf("count<", "  a = count([0.5], x => x > 1.5)\n  b = count(names, x => x == \"a\")").size, 2)
    assertEquals(copiesOf("count<", "  a = countAll(xs, isEven)"), List("count<int>#1", "count<int>#2"))
    assertEquals(copiesOf("apply<", "  a = apply(n, x => f\"{x}\")"), List("apply<long, string>#1"))
    assertEquals(copiesOf("apply<", "  a: list<int> = apply(1, x => [x])"), List("apply<int, list<int>>#1"))
    assertEquals(copiesOf("apply<", "  a = apply(1, same)"), List("apply<int, int>#1"))
    assertEquals(copiesOf("reduce<", "  a = reduce(names, 0, (sum, x) => sum + 1)"), List("reduce<string, int>#1"))
    assertEquals(copiesOf("count<", "  a = count(xs, wanted = x => x > 1)"), List("count<int>#1"))
    assertEquals(copiesOf("twice", "  a = twice(1, x => x + 1)"), List("twice#1"))

  test("equal functions share a copy"):
    val body = "  a = count(xs, x => x > 1)\n  b = count(xs, y => y > 1)\n  c = count(xs, x => x > 2)\n" +
      "  k = 1\n  m = 2\n  d = count(xs, x => x > k)\n  e = count(xs, x => x > m)"
    assertEquals(copiesOf("count<", body), List("count<int>#1", "count<int>#2", "count<int>#3"))

  test("only a flow input can be a function"):
    val message = "Only a flow input can be a function"
    def one(source: String) = errors(functions + source).map(_._1)
    assertEquals(one("flow bad(f: (int) -> int) -> g: (int) -> int\n  g = f").count(_ == message), 1)
    assertEquals(one("struct Bad\n  f: (int) -> int"), List(message))
    assertEquals(one("flow bad(f: list<(int) -> int>) -> n: int\n  n = 1"), List(message))
    assertEquals(one("flow bad(f: ((int) -> int) -> int) -> n: int\n  n = 1"), List(message))
    assertEquals(one("flow bad(f: (int) -> int) -> n: int\n  g: (int) -> int = f\n  n = 1").head, message)
    assertEquals(one("flow Main(f: (int) -> int) -> unit\n  _ = 1"), List(message))
    assertEquals(one("builtin bad(f: (int) -> int) -> n: int\n  @effects io.print\n  func bad(f int32) int32 { return f }"), List(message))
    val stored = "'f' is a function here, so it can only be called or given to a flow"
    assertEquals(one("flow bad(f: (int) -> int) -> n: int\n  g = f\n  n = 1"), List(stored))
    assertEquals(one("flow bad(f: (int) -> int) -> n: int\n  n = [f].length"), List(stored))
    assertEquals(one("flow bad<T>(f: (int) -> T) -> out: T\n  out = f"), List(stored))

  test("a function has to fit the input"):
    def call(line: String) =
      errors(s"${functions}flow run(xs: list<int>, names: list<string>) -> out: int\n  a = $line\n  out = 1").map(_._1)
    assertEquals(call("count(xs, (a, b) => true)"), List("'wanted' of 'count' needs a function with 1 input, found 2"))
    assertEquals(call("count(names, isEven)"), List("Expected int for 'n' of 'isEven', found string"))
    assertEquals(call("count(xs, x => x + 1)"), List("Expected bool, but '+' gives int"))
    assertEquals(call("count(xs, 3)"), List("Expected (int) -> bool for 'wanted' of 'count', found int"))
    assertEquals(call("count(xs, missing)"), List("Unknown name 'missing'"))
    assertEquals(call("reduce(xs, 0, isEven)"), List("'f' of 'reduce' needs a function with 2 inputs, found 1"))
    assertEquals(call("count([], x => true)"),
      List("Can't tell which type 'T' of 'count' is. Write the type of the value, such as list<int>[]"))
    assertEquals(call("same(x => x)"), List("A function can only be given to a list function or to an input that takes one"))
    assertEquals(call("twice(1, x => x).length").size, 1)

  test("effects follow the function"):
    val loud = "flow shout(xs: list<int>) -> unit\n  each(xs, x => say(f\"{x}\"))"
    val result = program(functions + loud)
    assertEquals(EffectSet.render(result.flows.find(_.name == "shout").get.effectiveEffects), "io.print")
    assertEquals(EffectSet.render(result.flows.find(_.name == "each<int>#1").get.effectiveEffects), "io.print")
    assertEquals(
      errors(functions + "flow quiet(xs: list<int>) -> out: int\n  @effects io.read\n  out = count(xs, x => loud(x))\n\n" +
        "flow loud(n: int) -> out: bool\n  say(\"x\")\n  out = true").map(_._1.takeWhile(_ != '{')),
      List("Flow 'quiet' declared @effects ")
    )

  test("a flow declares only the effects of its own body"):
    val source = functions +
      """builtin ask() -> text: string
        |  @effects io.read
        |  func ask() string { return "" }
        |
        |flow answers(n: int, next: (int) -> string) -> out: string
        |  @effects io.print
        |  say("go")
        |  out = next(n)
        |
        |flow run() -> out: string
        |  @effects io.print, io.read
        |  out = answers(1, x => ask()) + answers(1, x => "a")
        |""".stripMargin
    val effects = program(source).flows.map(f => f.name -> EffectSet.render(f.effectiveEffects)).toMap
    assertEquals(effects("answers#1"), "io.print, io.read")
    assertEquals(effects("answers#2"), "io.print")

  test("a function input can share a name with a flow"):
    assertEquals(errors(functions + "flow other(n: int, isEven: (int) -> int) -> out: int\n  out = isEven(n)"), Nil)
    assertEquals(errors(functions + "flow other(xs: list<int>, f: (int) -> int) -> out: list<int>\n  out = xs.map(f => f(1))")
      .map(_._1), List("'f' is a value here, so it can't be called"))

  test("functions can't hide a cycle or a contract"):
    assertEquals(errors(functions + "flow a(n: int) -> out: int\n  out = twice(n, x => a(x))").map(_._1),
      List("Recursive calls to flow 'a' are unsupported"))
    assertEquals(errors(functions + "flow a(f: (int) -> int) -> out: int\n  @ensures result == 1\n  out = 1").map(_._1),
      List("A flow with a function input can't have contracts yet"))

  test("reports a value or flow whose generated name is that of a copy"):
    val mk = """struct Pair<A, B>
               |  first: A
               |  second: B
               |
               |flow mk<A, B>(a: A, b: B) -> r: Pair<A, B>
               |  r = {first: a, second: b}
               |
               |""".stripMargin
    def message(body: String) = render(expectFailure(Parser.parseProgramDef(mk + body)))
    val hidden = message("flow use(n: int) -> r: int\n  mk_int_string = n\n" +
      "  other = mk(mk_int_string, \"b\")\n  r = other.first\n")
    assert(hidden.contains("'mk_int_string' and 'mk<int, string>' have the same name in generated code"), hidden)
    val both = message("flow Pair<A>(a: A, b: A) -> r: Pair<A, A>\n  r = {first: a, second: b}\n\n" +
      "flow Pair_int(n: int) -> r: int\n  r = Pair(n, n).first\n")
    assert(both.contains("have the same name in generated code"), both)
    unwrap(Parser.parseProgramDef(mk + "flow use(mk_int_string: int) -> r: int\n  r = mk(mk_int_string, 2).first\n\n" +
      "flow other() -> r: string\n  r = mk(1, \"a\").second\n"))

  test("stops at a type that grows with each call"):
    val flows = (1 to 40).map(i => s"flow f$i<T>(x: T) -> r: int\n  r = f${i + 1}({a: x, b: x})\n").mkString("\n")
    val grows = "struct Two<A, B>\n  a: A\n  b: B\n\n" + flows +
      "\nflow f41<T>(x: T) -> r: int\n  r = 1\n\nflow start() -> r: int\n  r = f1(1)\n"
    val text = render(expectFailure(Parser.parseProgramDef(grows)))
    assert(text.contains("needs a type whose name has more than 10000 characters"), text)
