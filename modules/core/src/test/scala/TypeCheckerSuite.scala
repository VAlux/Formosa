import lang.parser.Parser
import testsupport.TestSupport.*

/** One program for each kind of mistake, with its message and line. Every mistake must be reported once. */
class TypeCheckerSuite extends munit.FunSuite:
  private val declarations =
    """struct Point
      |  x: int
      |  y: int
      |
      |struct Size
      |  x: long
      |  y: long
      |
      |struct Named
      |  label: string
      |  at: Point
      |
      |enum Color
      |  Red
      |  Green
      |
      |flow one(n: int) -> r: int
      |  r = n
      |
      |builtin log(text: string) -> unit
      |  @effects log.write
      |
      |""".stripMargin

  private val offset = declarations.linesIterator.size

  private def errors(source: String): List[(String, Option[Int])] =
    Parser.parseProgramDef(declarations + source.stripMargin + "\n") match
      case Right(_)     => Nil
      case Left(report) => report.diagnostics.toList.map(d => d.message -> d.source.map(_.line - offset))

  private def rejects(body: String, message: String, line: Int = 2, output: String = "int")(using
      munit.Location
  ): Unit =
    val inputs = "n: int, big: long, text: string, flag: bool, p: Point, xs: list<int>, c: Color"
    assertEquals(errors(s"flow run($inputs) -> out: $output\n${body.stripMargin}"), List(message -> Some(line)))

  private def accepts(body: String, output: String = "int")(using munit.Location): Unit =
    val inputs = "n: int, big: long, text: string, flag: bool, p: Point, xs: list<int>, c: Color"
    assertEquals(errors(s"flow run($inputs) -> out: $output\n${body.stripMargin}"), Nil)

  test("calls"):
    rejects("  out = one(n, n)", "'one' needs 1 argument, found 2")
    rejects("  out = one()", "'one' needs 1 argument, found 0")
    rejects("  out = one(text)", "Expected int for 'n' of 'one', found string")
    rejects(
      "  x = 1\n  out = one(big)",
      "Expected int for 'n' of 'one', found long. Convert with intToLong or longToInt",
      3
    )
    rejects(
      "  out = missing(n)",
      "Unknown static asset, builtin, generated callable, or flow 'missing' referenced in flow 'run'"
    )
    rejects("  out = run(n, big, text, flag, p, xs, c)", "Recursive calls to flow 'run' are unsupported")
    rejects("  x = log(text)\n  out = 1", "'x' needs a value, but this gives none")

  test("names and outputs"):
    rejects("  y = 1\n  out = m", "Unknown name 'm'", 3)
    rejects("  x = 1", "Flow 'run' never assigns its output 'out'", 1)
    rejects("  out = text", "Output 'out' has type int, found string")
    rejects("  out = big", "Output 'out' has type int, found long. Convert with intToLong or longToInt")
    rejects(
      "  out = n",
      "Output 'out' has type string, found int. Put a number into text with f\"{value}\"",
      output = "string"
    )
    rejects("  var out = text\n  out := text", "Output 'out' has type int, found string")
    rejects("  var x = 1\n  x := text\n  out = x", "Variable 'x' has type int, found string", 3)

  test("conditions and operators"):
    rejects("  out = if n then 1 else 2", "An 'if' condition must be bool, found int")
    rejects("  out = if flag then 1 else text", "Output 'out' has type int, found string")
    rejects(
      "  x = if flag then n else text\n  out = 1",
      "Both branches of an 'if' must have the same type, found int and string"
    )
    rejects("  out = n and flag", "'and' needs bool on both sides, found int", output = "bool")
    rejects("  out = flag or n", "'or' needs bool on both sides, found int", output = "bool")
    rejects("  out = not n", "'not' needs bool, found int", output = "bool")
    rejects("  var x = 1\n  while n:\n    x := 2\n  out = x", "A 'while' condition must be bool, found int", 3)
    rejects(
      "  out = n + big",
      "Both sides of '+' must have the same type, found int and long. Convert with intToLong or longToInt"
    )

  test("conditions that call other flows or span lines"):
    rejects("  x = 1\n  if one(text) > 0:\n    x = 2\n  out = 1", "Expected int for 'n' of 'one', found string", 3)
    rejects(
      "  ys = [\n    n,\n    text\n  ]\n  out = 1",
      "Items in brackets must have the same type, found int and string",
      4
    )

  test("structs"):
    rejects("  out = p.z", "Struct 'Point' has no field 'z'")
    rejects("  out = n.z", "int has no field 'z'")
    rejects("  out = {x: 1}", "Struct 'Point' also needs 'y'", output = "Point")
    rejects("  out = {x: 1, y: 2, z: 3}", "Struct 'Point' has no field 'z'", output = "Point")
    rejects("  out = {x: 1, y: text}", "Field 'y' has type int, found string", output = "Point")
    rejects("  q = {x: 1, z: 2}\n  out = 1", "No struct has exactly the fields x, z")
    rejects(
      "  q = {x: 1, y: 2}\n  out = 1",
      "This value fits several structs: Point, Size. Write the type, such as x: Point = {...}"
    )
    rejects("  q = {x: big, y: n}\n  out = 1", "These values fit none of the structs Point, Size")
    rejects(
      "  q = {label: 1, at: p}\n  out = 1",
      "Field 'label' has type string, found int. Put a number into text with f\"{value}\""
    )
    accepts("  q = {x: big, y: 2}\n  out = 1")
    accepts("  q = {label: text, at: {x: 1, y: 2}}\n  out = q.at.x")

  test("arrays and lists"):
    rejects("  x = [n, text]\n  out = 1", "Items in brackets must have the same type, found int and string")
    rejects("  out = [1, 2, 3]", "Expected [int: 2], found an array of 3 item(s)", output = "[int: 2]")
    rejects("  out = [1, text]", "A list<int> can't hold string", output = "list<int>")
    rejects("  out = xs[big]", "An index must be int, found long. Convert with intToLong or longToInt")
    rejects("  out = n[0]", "Only an array or a list has an index, found int")
    rejects(
      "  y = xs.fold(0, (sum, x) => text) + big\n  out = 1",
      "'fold' starts with int, but its function gives string"
    )
    accepts("  out = big + xs.fold(0, (sum, x) => sum + big)", "long")
    accepts("  out = [1, 2]", "[long: 2]")
    accepts("  out = [[1, 2], []]", "list<list<double>>")

  test("match"):
    def matching(value: String, first: String) = s"  out =\n    $value match\n      case $first: 1\n      default: 2"
    rejects(matching("n", "1.5"), "This case is a double, but the matched value is int", 4)
    rejects(matching("text", "1"), "This case is an int, but the matched value is string", 4)
    rejects(matching("p", "1"), "Match supports only int, long, double, bool, string and enum values, found Point", 3)
    rejects("  out =\n    n match\n      case 1: 1\n      default: text", "Output 'out' has type int, found string", 5)
    rejects("  out =\n    c match\n      case Red: 1", "Non-exhaustive match on Color. Missing cases: Green", 3)
    rejects("  out =\n    c match\n      case Red: 1\n      case Blue: 2", "Unknown variant 'Color.Blue'", 5)
    rejects(
      "  n match\n    case 1: 10\n    default: log(text)\n  out = 1",
      "Statement-form match branches must be unit, found int",
      3
    )
    accepts(matching("big", "1"))

  test("loops"):
    rejects(
      "  out =\n    loop (i = 0):\n      if i > 3 then yield i else recur(text)",
      "'recur' needs int for 'i', found string",
      4
    )
    rejects(
      "  out =\n    loop (i = 0):\n      if i > 3 then yield i else recur(1, 2)",
      "'recur' in flow 'run' expects 1 argument(s) to match loop-carried bindings, got 2",
      4
    )
    rejects("  out =\n    loop (i = 0):\n      recur(i)", "A loop needs a 'yield' to give a value", 3)
    rejects(
      "  for x in n:\n    log(text)\n  out = 1",
      "'for' needs a range such as 0..10, a list or an array, found int"
    )
    rejects(
      "  for x in 0..big + n:\n    y = x\n  out = 1",
      "Both sides of '+' must have the same type, found long and int. Convert with intToLong or longToInt"
    )
    accepts("  out =\n    loop (i = 0, j = i + 1):\n      if i > 3 then yield j else recur(j, i)")

  test("bindings with a type"):
    accepts("  q: Point = {x: 1, y: 2}\n  out = q.x")
    accepts("  names: list<string> = []\n  out = names.length")
    accepts("  color: Color = Color.Red\n  out = 1")
    accepts("  var total: long = 0\n  total := big\n  out = 1")
    accepts("  out: int = 1")
    accepts("  x =\n    do:\n      y: list<[long: 2]> = [[1, 2]]\n      yield y[0][1]\n  out = x", "long")
    accepts(
      "  out =\n    loop (i: long = 0, seen: list<int> = []):\n" +
        "      if i > big then yield seen.length else recur(i + 1, seen)"
    )
    rejects("  x: int = text\n  y = x + 1\n  out = y", "'x' has type int, found string")
    rejects("  x: Missing = 1\n  out = 1", "Unknown type 'Missing'")
    rejects("  x: unit = log(text)\n  out = 1", "'x' can't have the type unit")
    rejects("  out: long = 1", "Output 'out' has type int, found long. Convert with intToLong or longToInt")
    rejects(
      "  var total: long = 0\n  total := n\n  out = 1",
      "Variable 'total' has type long, found int. Convert with intToLong or longToInt",
      3
    )

  test("reports a malformed type in a binding"):
    def message(line: String) = errors(s"flow run(n: int) -> out: int\n  $line\n  out = n").map(_._1).mkString
    assertEquals(message("x: 5 = n"), "Unknown type '5'")
    assert(message("x: list< = n").contains("Expected a type after 'x:', found 'list<'"), message("x: list< = n"))
    assert(message("_: int = n").contains("'_' can't have a type"), message("_: int = n"))

  test("a written type is part of the fingerprint only where there is one"):
    def hash(binding: String) =
      val source = s"struct A\n  n: int\n\nstruct B\n  n: int\n\nflow run(a: A) -> out: int\n  $binding\n  out = 1\n"
      versioning.Fingerprint.hash(unwrap(Parser.parseProgramDef(source)).flows.head.statements)
    assertNotEquals(hash("x: A = {n: 1}"), hash("x: B = {n: 1}"))
    assertNotEquals(hash("x: int = 1"), hash("x = 1"))

  test("several mistakes are reported together, each once"):
    assertEquals(
      errors("flow run(n: int) -> out: int\n  a = missing\n  b = a + 1\n  c = one(b, a)\n  out = n + true"),
      List(
        "Unknown name 'missing'" -> Some(2),
        "'one' needs 1 argument, found 2" -> Some(4),
        "Both sides of '+' must have the same type, found int and bool" -> Some(5)
      )
    )

  test("a flow with a mistake doesn't cause errors in its callers"):
    assertEquals(
      errors("flow bad(n: int) -> r: int\n  r = true\n\nflow run(n: int) -> out: int\n  out = bad(n)"),
      List("Output 'r' has type int, found bool" -> Some(2))
    )

  private def testErrors(line: String): List[(String, Option[Int])] =
    errors(s"flow run(n: int) -> out: int\n  out = n\n\n  test t\n    a = run(1)\n    $line")

  test("flow tests"):
    assertEquals(
      testErrors("expect run(true) == 1"),
      List("Test 't': Expected int for 'n' of 'run', found bool" -> Some(6))
    )
    assertEquals(testErrors("expect run(1, 2) == 1"), List("Test 't': 'run' needs 1 argument, found 2" -> Some(6)))
    assertEquals(testErrors("expect b == 1"), List("Test 't': Unknown name 'b'" -> Some(6)))
    assertEquals(testErrors("expect a"), List("Test 't': 'expect' needs bool, found int" -> Some(6)))
    assertEquals(
      testErrors("expect a == \"x\""),
      List("Test 't': Both sides of '==' must have the same type, found int and string" -> Some(6))
    )

  test("flow test arguments"):
    def checkTest(line: String) = errors(s"flow half(n: int) -> int\n  half = n / 2\n\n  test t\n    $line")
    assertEquals(checkTest("expect half(1, 2) == 1"), List("Test 't': 'half' needs 1 argument, found 2" -> Some(5)))
    assertEquals(
      checkTest("expect half(\"a\") == 1"),
      List("Test 't': Expected int for 'n' of 'half', found string" -> Some(5))
    )
    assertEquals(checkTest("expect half(4) == 2"), Nil)

  test("a flow can call a later flow, but not in a cycle"):
    assertEquals(errors("flow run(n: int) -> out: int\n  out = after(n)\n\nflow after(n: int) -> r: int\n  r = n"), Nil)
    assertEquals(
      errors("flow a(n: int) -> r: int\n  r = b(n)\n\nflow b(n: int) -> r: int\n  r = a(n)"),
      List("Flows can't call each other in a cycle: a -> b -> a" -> Some(1))
    )

  test("effects follow calls to later flows"):
    val program = unwrap(
      Parser.parseProgramDef(
        declarations + "flow Main() -> unit\n  say(\"a\")\n\nflow say(text: string) -> unit\n  log(text)\n"
      )
    )
    assertEquals(program.flows.map(f => f.name -> f.inferredEffects).toMap.apply("Main"), Set("log.write"))
    assertEquals(program.flows.map(_.name), List("one", "Main", "say"))

  test("equality on structs, arrays and lists"):
    accepts("  out = p == p", "bool")
    accepts("  out = xs != [1]", "bool")
    accepts("  out = [p] == [p] and list<Point>[p] == [p]", "bool")
    accepts("  other: Named = {label: text, at: p}\n  out = other == {other with label: \"b\"}", "bool")
    rejects("  out = p == xs", "Both sides of '==' must have the same type, found Point and list<int>", output = "bool")

  test("equality needs values without bytes"):
    val blob = "struct Blob\n  data: bytes\n\n"
    def flow(input: String, body: String) = s"${blob}flow same($input) -> out: bool\n  out = $body"
    assertEquals(
      errors(flow("b: Blob", "b == b")),
      List("Operator '==' can't compare Blob, because it holds bytes" -> Some(5))
    )
    assertEquals(
      errors(flow("bs: list<Blob>", "bs != []")),
      List("Operator '!=' can't compare list<Blob>, because it holds bytes" -> Some(5))
    )
    assertEquals(errors(flow("d: bytes", "d == d")), List("Operator '==' can't compare bytes" -> Some(5)))
