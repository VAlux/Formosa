import entrypoint.Core
import _root_.backend.go.GoBackend
import lang.compiler.TestRunner
import lang.parser.Parser

import java.nio.file.Files
import testsupport.TestSupport.*

class TestRunnerSuite extends munit.FunSuite:

  private def core = Core(GoBackend)

  private def writeTempProgram(contents: String) =
    val file = Files.createTempFile("formosa-test-runner-", ".fz")
    Files.writeString(file, contents)
    file

  test("runs tests for a pure flow that is not reachable from Main"):
    val file = writeTempProgram(
      """@import std/foundation.fz
        |
        |flow helper(n: int) -> result: int
        |  result = clamp(n + 3, 0, 10)
        |
        |  test clamps after addition
        |    expect helper(4) == 7
        |
        |  test clamps upper bound
        |    expect helper(9) == 10
        |""".stripMargin
    )
    val program = unwrap(Parser.parseProgramDef(file))
    unwrap(TestRunner.run(core)(program))

  test("runs flows and tests that use constants of every type"):
    val file = writeTempProgram(
      """const Limit = 40
        |const Rate = 1.5
        |const Greeting = "hi \"you\""
        |const Strict = true
        |const Big = 3000000000
        |
        |struct Shot
        |  x: long
        |  power: double
        |
        |flow shot(n: int) -> out: Shot
        |  var x = n
        |  if x > Limit and Strict:
        |    x := Limit
        |  out = {x: if x == Limit then Limit else Big, power: Rate * 2.0}
        |
        |  test takes the type of each field
        |    expect shot(Limit + 1) == {x: Limit, power: 3.0}
        |    expect shot(1).x == Big
        |
        |flow greeting(strict: bool) -> text: string
        |  text = if strict == Strict then Greeting else ""
        |
        |  test keeps quotes
        |    expect greeting(Strict) == "hi \"you\""
        |""".stripMargin
    )
    unwrap(TestRunner.run(core)(unwrap(Parser.parseProgramDef(file))))

  test("compares structs, arrays and lists in flows"):
    val file = writeTempProgram(
      """struct Item
        |  name: string
        |  sizes: list<int>
        |
        |struct Box
        |  corners: [Item: 2]
        |  items: list<Item>
        |
        |flow item(name: string, last: int) -> out: Item
        |  out = {name: name, sizes: [1, last]}
        |
        |flow box(last: int, extra: bool) -> out: Box
        |  items = [item("c", last)] + (if extra then list<Item>[item("d", 0)] else [])
        |  out = {corners: [item("a", 1), item("b", 2)], items: items}
        |
        |flow same(a: Box, b: Box) -> out: bool
        |  out = a == b
        |
        |flow differs(a: Box, b: Box) -> out: bool
        |  out = a != b
        |
        |flow empty(xs: list<Item>) -> out: bool
        |  out = xs == [] and [] == xs
        |
        |  test compares every level
        |    expect same(box(3, false), box(3, false))
        |    expect not differs(box(3, true), box(3, true))
        |    expect differs(box(3, false), box(4, false))
        |    expect not same(box(3, false), box(3, true))
        |    expect empty([])
        |    expect not empty([item("a", 1)])
        |""".stripMargin
    )
    unwrap(TestRunner.run(core)(unwrap(Parser.parseProgramDef(file))))

  test("joins and interpolates strings"):
    val file = writeTempProgram(
      """const Limit = 3
        |
        |flow label(n: int, l: long, ok: bool, s: string) -> out: string
        |  strconv = n + 1
        |  out = f"{{{n}}} {l} {ok} {s} {strconv} of {Limit}" + "!"
        |
        |  test formats scalars
        |    expect label(-1, 9223372036854775807, true, "é\"") == "{-1} 9223372036854775807 true é\" 0 of 3!"
        |    n = 4
        |    expect f"{n}/{Limit}: {label(1, 2, false, f"{n}")}" == "4/3: {1} 2 false 4 2 of 3!"
        |
        |flow decimals(f: float, d: double) -> out: string
        |  out = f"{f} {d} {1.5}"
        |
        |  test decimals have no exponent
        |    expect decimals(0.1, 2.0) == "0.1 2 1.5"
        |    expect decimals(0.5, 0.0000001) == "0.5 0.0000001 1.5"
        |
        |flow repeated(text: string, n: int) -> out: string
        |  var line = ""
        |  var i = 0
        |  while i < n:
        |    line := line + f"{text}{if i == n - 1 then "" else ","}"
        |    i := i + 1
        |  _ = f"{i}"
        |  out = line
        |
        |  test joins in a loop
        |    expect repeated("ab", 3) == "ab,ab,ab"
        |""".stripMargin
    )
    unwrap(TestRunner.run(core)(unwrap(Parser.parseProgramDef(file))))

  test("runs arithmetic, comparisons and equality operators"):
    val file = writeTempProgram(
      """enum Phase
        |  Focus
        |  Break
        |
        |struct Timer
        |  left: long
        |  phase: Phase
        |
        |flow mix(a: int, b: int) -> out: int
        |  out = (a + 999) / b - a % b * 2
        |
        |  test divides by zero to zero
        |    expect mix(5, 0) == 0
        |    expect mix(1001, 1000) == 0
        |    expect mix(-2147483648, -1) == 2147482649
        |
        |flow wrap(a: int, l: long) -> out: bool
        |  out = a + 1 < a and l + 1 < l and -a == a * -1
        |
        |  test wraps at the maximum
        |    expect wrap(2147483647, 9223372036854775807)
        |    expect not wrap(1, 1)
        |
        |flow scale(d: double, by: double) -> out: double
        |  out = d * 2 / by + 1.5 / 2
        |
        |  test decimals
        |    expect scale(1.5, 2.0) == 2.25
        |    expect scale(1.5, 0.0) == 0.75
        |
        |flow change(t: Timer, s: string) -> out: bool
        |  next: long
        |  out = t.left - 1 >= 0 and t.phase == Phase.Focus and s != "x" and (s == "a") == true
        |
        |  test compares fields
        |    expect change({left: 1, phase: Phase.Focus}, "a")
        |    expect not change({left: 0, phase: Phase.Focus}, "a")
        |    expect not change({left: 1, phase: Phase.Break}, "a") and 1 + 1 == 2
        |
        |flow constants() -> out: long
        |  out = 2147483647 + 1 - 10 / 0
        |
        |  test constants
        |    expect constants() == 2147483647 + 1
        |    expect constants() - 1 == 2147483647
        |
        |flow count(n: int) -> out: int
        |  var i = 0
        |  var sum = 0
        |  while i < n:
        |    i := i + 1
        |    sum := sum + i
        |  out = sum
        |
        |  test loops
        |    expect count(4) == 10
        |""".stripMargin.replace("  next: long\n", "")
    )
    unwrap(TestRunner.run(core)(unwrap(Parser.parseProgramDef(file))))

  test("runs struct updates without changing the original"):
    val file = writeTempProgram(
      """enum Phase
        |  Focus
        |  Break
        |
        |struct Clock
        |  left: long
        |  phase: Phase
        |
        |struct Twin
        |  left: long
        |  phase: Phase
        |
        |struct Timer
        |  clock: Clock
        |  paused: bool
        |
        |flow start(left: long) -> t: Timer
        |  t = {clock: {left: left, phase: Phase.Focus}, paused: false}
        |
        |flow tick(t: Timer) -> next: Timer
        |  next = {t with clock: {t.clock with left: t.clock.left - 1, phase: Phase.Break}}
        |
        |  test changes nested fields only
        |    before = start(10)
        |    after = tick({before with paused: true})
        |    expect after.clock.left == 9 and after.clock.phase == Phase.Break
        |    expect after.paused
        |    expect before == {clock: {left: 10, phase: Phase.Focus}, paused: false}
        |
        |flow left(t: Timer) -> out: long
        |  clock = {t.clock with left: 7}
        |  other = {start(4) with paused: true}
        |  out = clock.left + other.clock.left
        |
        |  test finds the type without a destination
        |    expect left(start(1)) == 11
        |
        |flow drain(t: Timer) -> out: Timer
        |  var now = t
        |  while now.clock.left > 0:
        |    now := tick(now)
        |    now := {now with paused: not now.paused}
        |  out = now
        |
        |  test updates mutable values
        |    expect drain(start(3)) == {clock: {left: 0, phase: Phase.Break}, paused: true}
        |""".stripMargin
    )
    unwrap(TestRunner.run(core)(unwrap(Parser.parseProgramDef(file))))

  test("runs statement branches and nested loops"):
    val file = writeTempProgram(
      """flow grade(n: int) -> out: string
        |  var out = "low"
        |  if n > 90:
        |    out := "top"
        |  else if n > 50:
        |    out := "mid"
        |
        |  test each branch
        |    expect grade(95) == "top"
        |    expect grade(60) == "mid"
        |    expect grade(5) == "low"
        |
        |flow both(b: bool) -> out: long
        |  var x = 0
        |  var out = 0
        |  if b:
        |    x := 1
        |    out := 10
        |  else:
        |    x := 2
        |  if x == 2:
        |    out := out + 5
        |
        |  test joins every variable
        |    expect both(true) == 10
        |    expect both(false) == 5
        |
        |flow primes(limit: int) -> count: int
        |  var n = 2
        |  var found = 0
        |  while n <= limit:
        |    var d = 2
        |    var prime = true
        |    while d * d <= n and prime:
        |      if n % d == 0:
        |        prime := false
        |      d := d + 1
        |    if prime:
        |      found := found + 1
        |    n := n + 1
        |  count = found
        |
        |  test nested loops
        |    expect primes(30) == 10
        |    expect primes(1) == 0
        |
        |flow inside(n: int) -> out: int
        |  out =
        |    loop (i = 0, sum = 0):
        |      if i > 2:
        |        ignored = grade(i)
        |      if i >= n then
        |        yield sum
        |      else
        |        recur(i + 1, (sum
        |          + i))
        |
        |  test statement in a loop expression
        |    expect inside(5) == 10
        |""".stripMargin
    )
    unwrap(TestRunner.run(core)(unwrap(Parser.parseProgramDef(file))))

  test("runs tests for concatString when each call reuses the previous result"):
    val file = writeTempProgram(
      """@import std/foundation.fz
        |
        |flow helper() -> result: string
        |  step1 = concatString("form", "osa")
        |  step2 = concatString(step1, "-")
        |  step3 = concatString(step2, "lang")
        |  result = concatString("[", step3)
        |
        |  test reuses prior concat results safely
        |    expect helper() == "[formosa-lang"
        |""".stripMargin
    )
    val program = unwrap(Parser.parseProgramDef(file))
    unwrap(TestRunner.run(core)(program))

  test("aggregates failures across multiple tested flows"):
    val program = unwrap(Parser.parseProgramDef(
      """flow add1(x: int) -> result: int
        |  result = x
        |
        |flow helperA(n: int) -> result: int
        |  result = add1(n)
        |
        |  test helper a
        |    expect helperA(1) == 2
        |
        |flow helperB(n: int) -> result: int
        |  result = add1(n)
        |
        |  test helper b
        |    expect helperB(1) == 2
        |""".stripMargin
    ))

    val report = expectFailure(TestRunner.run(core)(program))
    assertEquals(report.diagnostics.size, 2)
    assert(report.diagnostics.forall(_.message.contains("Flow tests failed")), render(report))

  test("the compiled flight policy agrees with all 36 decisions, including pairs outside the proof"):
    val text = Files.readString(java.nio.file.Path.of("examples/flight-control-system/domain.fz"))
    val policy = text.substring(text.indexOf("enum FlightStatus")).linesIterator
      .drop(1).takeWhile(line => !line.matches("^(struct|flow (?!canTransition)|enum|const).*")).mkString("enum FlightStatus\n", "\n", "\n")
    val states = List("Scheduled", "Delayed", "Departed", "InAir", "Landed", "Cancelled")
    val expected = List("011001", "001001", "000100", "000010", "000000", "000000")
    val matrix = for
      (source, row) <- states.zip(expected)
      (target, bit) <- states.zip(row)
    yield s"    expect canTransition(FlightStatus.$source, FlightStatus.$target) == ${bit == '1'}"
    def run(src: String) =
      val code = src + "  test all pairs\n" + matrix.mkString("\n")
      TestRunner.run(core)(unwrap(Parser.parseProgramDef(code)))
    unwrap(run(policy))
    val failure = expectFailure(run(policy.replace("{Departed, Cancelled}", "{Departed, Cancelled, InAir}")))
    assert(render(failure).contains("FlightStatus.Delayed, FlightStatus.InAir"), render(failure))

  test("runs enum policies and flight API tests without generation"):
    for name <- List("verified-permissions", "verified-approval-limits", "flight-control-system/api") do
      val program = unwrap(Parser.parseProgramDef(java.nio.file.Path.of(s"examples/$name.fz")))
      unwrap(TestRunner.run(core)(program))

  test("failed comparisons show actual and expected values"):
    val program = unwrap(Parser.parseProgramDef(
      """enum Phase
        |  Focus
        |  Rest
        |
        |struct State
        |  phase: Phase
        |  label: string
        |  counts: [int: 2]
        |  total: long
        |
        |flow state(n: int) -> s: State
        |  s = {phase: Phase.Rest, label: "a\\u001b[K", counts: [n, 2], total: 5}
        |
        |  test differs
        |    expect state(1) == {phase: Phase.Focus, label: "b", counts: [1, 3], total: 6}
        |
        |flow small(n: int) -> m: int
        |  m = n
        |
        |  test bounds
        |    expect small(7) < 5
        |    expect small(7) != 7
        |""".stripMargin.replace("\\\\", "\\")
    ))
    val report = render(expectFailure(TestRunner.run(core)(program)))
    assert(report.contains("""actual   {phase: Phase.Rest, label: "a\x1b[K", counts: [1, 2], total: 5}"""), report)
    assert(report.contains("""expected {phase: Phase.Focus, label: "b", counts: [1, 3], total: 6}"""), report)
    assert(report.contains("expected < 5"), report)
    assert(report.contains("expected anything but 7"), report)

  test("long failure values are shortened"):
    val program = unwrap(Parser.parseProgramDef(
      s"""flow text() -> s: string
         |  s = "${"x" * 3000}"
         |
         |  test differs
         |    expect text() == ""
         |""".stripMargin
    ))
    val report = render(expectFailure(TestRunner.run(core)(program)))
    assert(report.contains("... (1002 more characters)"), report.takeRight(200))

  test("assertions see variables that a test body updates"):
    val file = writeTempProgram(
      """flow same(n: int) -> out: int
        |  out = n
        |
        |  test plain update
        |    var i = 0
        |    i := 7
        |    expect i == 7
        |    i := same(i) + 1
        |    expect i == 8
        |
        |  test while
        |    var i = 0
        |    var sum = 0
        |    while i < 5:
        |      i := i + 1
        |      spare = i
        |      sum := sum + i
        |    expect i == 5
        |    expect sum == 15
        |
        |  test branches
        |    var i = 0
        |    if i == 0:
        |      i := 2
        |      i := i + 1
        |    else:
        |      i := 9
        |    expect i == 3 and same(i) == 3
        |    while i < 10:
        |      if i == 4:
        |        i := 20
        |      else:
        |        i := i + 1
        |    expect i == 20
        |
        |  test unused binding
        |    unused = 3
        |    var other = 1
        |    other := 2
        |    expect same(1) == 1
        |""".stripMargin
    )
    unwrap(TestRunner.run(core)(unwrap(Parser.parseProgramDef(file))))

  test("for counts through a range that excludes its upper bound"):
    val file = writeTempProgram(
      """flow digits(low: int, high: int) -> out: string
        |  var text = ""
        |  for x in low..high:
        |    text := text + f"{x} "
        |  out = text
        |
        |  test bounds
        |    expect digits(0, 4) == "0 1 2 3 "
        |    expect digits(-2, 1) == "-2 -1 0 "
        |    expect digits(3, 3) == ""
        |    expect digits(5, 2) == ""
        |    expect digits(2147483645, 2147483647) == "2147483645 2147483646 "
        |
        |flow table(rows: int) -> out: string
        |  var text = ""
        |  for row in 1..rows + 1:
        |    for column in 1..row + 1:
        |      if row != 2:
        |        text := text + f"{row * column},"
        |    text := text + ";"
        |  out = text
        |
        |  test nested loops
        |    expect table(3) == "1,;;3,6,9,;"
        |
        |flow longSum(low: long, count: int) -> sum: long
        |  var total = low
        |  for x in 1..low:
        |    total := total + x
        |  for _ in 0..count:
        |    total := total * 2
        |  sum = total
        |
        |  test long bounds and an unnamed counter
        |    expect longSum(4, 3) == 80
        |
        |flow shrinking(n: int) -> runs: int
        |  var left = n
        |  var count = 0
        |  for x in 0..left:
        |    left := left - 1
        |    count := count + 1
        |  runs = count * 10 + left
        |
        |  test the upper bound is evaluated once
        |    expect shrinking(4) == 40
        |
        |flow inRegion(n: int) -> out: int
        |  out = do:
        |    for x in 0..n:
        |      if x > 1:
        |        _ = digits(0, x)
        |    yield n
        |
        |  test regions and test bodies
        |    var sum = 0
        |    for x in 0..5:
        |      sum := sum + x
        |    expect sum == 10
        |    for x in 5..7:
        |      sum := sum + x
        |    expect sum == 21
        |    for unused in 0..2:
        |      _ = inRegion(1)
        |    expect inRegion(3) == 3
        |""".stripMargin
    )
    unwrap(TestRunner.run(core)(unwrap(Parser.parseProgramDef(file))))

  test("lists grow, transform and keep their values"):
    val file = writeTempProgram(
      """struct Point
        |  x: int
        |  tags: list<string>
        |
        |enum Side
        |  Left
        |  Right
        |
        |flow evens(xs: list<int>) -> out: list<int>
        |  out = xs.filter(x => x % 2 == 0).map(x => x * 10)
        |
        |  test literals follow the other side
        |    expect evens([1, 2, 3, 4]) == [20, 40]
        |    expect [20] == evens([2])
        |    expect evens([1]) == []
        |    expect evens([]).length == 0
        |    expect list<int>[20] == evens([2, 3])
        |    expect evens([2]) != [20, 20]
        |
        |flow intoLong(n: int) -> out: long
        |  out = if n > 0 then 2 else 1
        |
        |flow collect(n: int) -> out: list<long>
        |  var out = []
        |  for x in 0..n:
        |    out := out + [intoLong(x)]
        |
        |  test an empty output takes its type
        |    expect collect(3) == [1, 2, 2]
        |
        |flow words(xs: list<string>) -> out: string
        |  out = xs.fold("", (text, x) => if text == "" then x else f"{text} {x}")
        |
        |  test joins in order
        |    expect words(["a", "b", "c"]) == "a b c"
        |    expect words([]) == ""
        |
        |flow branches(n: int) -> out: list<int>
        |  base = list<int>[1] + [2]
        |  left = base + [3]
        |  right = base + [4]
        |  var grown = left
        |  for x in right.drop(1):
        |    grown := grown + [x + n]
        |  kept = grown.take(3) + [9]
        |  out = left + right + grown + kept
        |
        |  test values that share memory stay apart
        |    expect branches(0) == [1, 2, 3, 1, 2, 4, 1, 2, 3, 2, 4, 1, 2, 3, 9]
        |
        |flow queue(n: int) -> total: int
        |  var waiting = list<int>[]
        |  var sum = 0
        |  for x in 0..n:
        |    waiting := waiting + [x]
        |    if waiting.length > 3:
        |      sum := sum + waiting[0]
        |      waiting := waiting.drop(1)
        |  total = sum
        |
        |  test a queue drops its first item
        |    expect queue(100000) == queue(100000)
        |    expect queue(6) == 3
        |
        |flow tagged(points: list<Point>) -> out: list<Point>
        |  out = points.map(p => {p with tags: p.tags + ["seen"]})
        |
        |  test structs and nested lists
        |    before = {x: 1, tags: ["a"]}
        |    expect tagged([before, {x: 2, tags: []}]) == [{x: 1, tags: ["a", "seen"]}, {x: 2, tags: ["seen"]}]
        |    expect before.tags == ["a"]
        |
        |flow grid(rows: int) -> out: list<list<int>>
        |  var out = []
        |  for y in 0..rows:
        |    var row = list<int>[]
        |    for x in 0..y:
        |      row := row + [x * y]
        |    out := out + [row]
        |
        |  test lists of lists
        |    expect grid(3) == [[], [0], [0, 2]]
        |    expect grid(3)[2][1] == 2
        |    expect grid(3).map(row => row.fold(0, (sum, x) => sum + x)).fold(0, (sum, x) => sum + x) == 2
        |
        |flow sides(n: int) -> out: int
        |  order = list<Side>[Side.Left, Side.Right, Side.Left]
        |  var lefts = 0
        |  for side in order:
        |    if side == Side.Left:
        |      lefts := lefts + 1
        |  for x in [1, 2, 3]:
        |    lefts := lefts + x
        |  out = lefts + order.map(_ => n).length + [1, 2].length
        |
        |  test enums, arrays and unused items
        |    expect sides(7) == 13
        |
        |flow parts(xs: list<double>) -> out: list<double>
        |  out = xs.take(2) + xs.drop(2)
        |
        |  test counts are limited to the list
        |    expect parts([1, 2.5, 3]) == [1.0, 2.5, 3.0]
        |    expect parts([1]) == [1]
        |    xs = list<int>[1, 2]
        |    expect xs.take(-1) == []
        |    expect xs.drop(-1) == xs
        |    expect xs.take(9) == xs
        |    expect xs.drop(9) == []
        |    var i = 0
        |    for x in xs.map(x => x * 2):
        |      i := i + x
        |    expect i == 6
        |
        |flow empty(on: bool, xs: list<int>) -> out: list<int>
        |  a = if on then xs else []
        |  b =
        |    on match
        |      case true: []
        |      default: xs
        |  out = a + b + (if xs.length > 0 and xs[0] > 5 then [0] else [])
        |
        |  test empty branches
        |    expect empty(true, [7]) == [7, 0]
        |    expect empty(false, []) == []
        |""".stripMargin
    )
    unwrap(TestRunner.run(core)(unwrap(Parser.parseProgramDef(file))))

  test("strings compare by code point and sortBy orders items"):
    val file = writeTempProgram(
      """struct Entry
        |  name: string
        |  score: int
        |
        |enum Side
        |  Left
        |  Right
        |
        |flow before(a: string, b: string) -> yes: bool
        |  yes = a < b
        |
        |  test follows code points
        |    expect before("a", "b")
        |    expect not before("a", "a")
        |    expect before("Z", "a")
        |    expect before("", "a")
        |    expect before("a", "ab")
        |    expect before("z", "é")
        |    expect before("\uFFFD", "😀")
        |    expect "a" < "b"
        |    expect "b" >= "a"
        |
        |flow ranked(entries: list<Entry>) -> out: list<Entry>
        |  out = entries.sortBy(e => -e.score)
        |
        |  test equal keys keep their order
        |    ada = {name: "Ada", score: 5}
        |    alan = {name: "Alan", score: 9}
        |    grace = {name: "Grace", score: 5}
        |    entries = list<Entry>[grace, alan, ada]
        |    expect ranked(entries) == [alan, grace, ada]
        |    expect ranked(entries.sortBy(e => e.name)) == [alan, ada, grace]
        |    expect entries == [grace, alan, ada]
        |    expect ranked([]) == []
        |    expect ranked([ada]) == [ada]
        |
        |flow cmp(xs: list<int>) -> out: list<int>
        |  slices = xs.sortBy(x => x)
        |  out = slices
        |
        |  test names of Go packages stay usable
        |    expect cmp([3, -1, 2]) == [-1, 2, 3]
        |
        |flow number(side: Side) -> n: int
        |  n =
        |    side match
        |      case Left: 1
        |      case Right: 0
        |
        |flow kinds(n: int) -> out: string
        |  words = ["b", "é", "", "a"].sortBy(w => w).fold("", (text, w) => f"{text}{w},")
        |  decimals = [2.5, -1, 0].sortBy(d => d).map(d => f"{d}").fold("", (text, d) => f"{text}{d},")
        |  longs = list<long>[5000000000, 1].sortBy(l => l)[0]
        |  sides = list<Side>[Side.Left, Side.Right].sortBy(s => number(s))[0] == Side.Right
        |  nested = list<list<int>>[[1, 2], [3]].sortBy(row => row.length)[0][0]
        |  same = [3, 1, 2].sortBy(_ => n)[0]
        |  out = f"{words} {decimals} {longs} {sides} {nested} {same}"
        |
        |  test every key type
        |    expect kinds(0) == ",a,b,é, -1,0,2.5, 1 true 3 3"
        |
        |flow many(count: int) -> ok: bool
        |  var xs = list<int>[]
        |  var seed = 7
        |  for _ in 0..count:
        |    seed := seed * 1103515245 + 12345
        |    xs := xs + [seed]
        |  sorted = xs.sortBy(x => x)
        |  var good = sorted.length == count
        |  for i in 1..count:
        |    good := good and sorted[i - 1] <= sorted[i]
        |  ok = good
        |
        |  test a long list
        |    expect many(100000)
        |""".stripMargin
    )
    unwrap(TestRunner.run(core)(unwrap(Parser.parseProgramDef(file))))

  test("list failures show values and source lines"):
    def failure(body: String): String =
      val file = writeTempProgram(s"flow item(xs: list<string>, i: int) -> out: string\n  out = xs[i]\n\n  test case\n    $body\n")
      render(expectFailure(TestRunner.run(core)(unwrap(Parser.parseProgramDef(file)))))
    val differs = failure("expect list<string>[item([\"a\"], 0), \"b\"] == [\"a\"]")
    assert(differs.contains("actual   [\"a\", \"b\"]") && differs.contains("expected [\"a\"]"), differs)
    val outside = failure("expect item([\"a\"], 3) == \"\"")
    assert(outside.contains(":2: index 3 is out of range for a list of length 1"), outside)

  test("a wrong assertion after an update fails and shows the current value"):
    val file = writeTempProgram(
      """flow same(n: int) -> out: int
        |  out = n
        |
        |  test counts
        |    var i = 0
        |    while i < 5:
        |      i := i + 1
        |    expect i == 0
        |""".stripMargin
    )
    val report = TestRunner.run(core)(unwrap(Parser.parseProgramDef(file))).left.toOption.get
    val output = report.diagnostics.flatMap(_.detailBlocks).map(_.content).mkString
    assert(output.contains("actual   5"), output)

  test("an index out of range in a flow test names the source line"):
    val file = writeTempProgram(
      """flow pick(i: int) -> out: int
        |  xs = [1, 2, 3]
        |  out = xs[i]
        |
        |  test in range
        |    expect pick(2) == 3
        |
        |  test out of range
        |    expect pick(3) == 0
        |""".stripMargin
    )
    val report = TestRunner.run(core)(unwrap(Parser.parseProgramDef(file))).left.toOption.get
    val output = report.diagnostics.flatMap(_.detailBlocks).map(_.content).mkString
    assert(output.contains(s"${file.getFileName}:3: index 3 is out of range for an array of length 3"), output)
    assert(!output.contains("goroutine"), output)
