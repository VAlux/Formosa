package verification.smt

import lang.parser.Parser
import lang.verification.ProgramVerifier
import testsupport.TestSupport.*

import java.nio.file.{Files, Path}

class FlowVerificationSuite extends munit.FunSuite:
  private val available = sys.env.contains("FORMOSA_Z3_PATH") ||
    sys.env.getOrElse("PATH", "").split(java.io.File.pathSeparator).exists(d => Files.isExecutable(Path.of(d, "z3")))

  private def verify(src: String, focus: Option[String] = None) =
    assume(available, "Install Z3 to run the integration suite")
    val program = unwrap(Parser.parseProgramDef(src.stripMargin))
    ProgramVerifier.verify(program, new Z3Verifier(), focus)

  private def failure(src: String): String = render(expectFailure(verify(src)))

  test("proves constants, identities, arithmetic and Boolean connectives"):
    val report = unwrap(
      verify(
        """flow id(x: long) -> value: long
        |  @ensures result == x
        |  @ensures result * 2 == x + x
        |  @ensures -result == 0 - x
        |  value = x
        |flow constant() -> answer: int
        |  @ensures result == 42 and 42 != 4
        |  answer = 42
        |flow logic(a: bool, b: bool) -> out: bool
        |  @ensures result == (a implies b)
        |  out = not a or b"""
      )
    )
    assertEquals(report.flows.map(_.name), List("id", "constant", "logic"))

  test("proves a stock rule written with operators without assumptions"):
    val src =
      """flow restock(stock: int, incoming: int, limit: int) -> next: int
        |  @requires stock >= 0 and stock <= limit and incoming >= 0
        |  @ensures result >= stock and result <= limit
        |  @ensures incoming <= limit - stock implies result == stock + incoming
        |  space = limit - stock
        |  next = stock + (if incoming <= space then incoming else space)"""
    assert(unwrap(verify(src)).flows.nonEmpty)
    val message = failure(src.replace("incoming <= space then", "stock + incoming <= limit then"))
    assert(message.contains("incoming = "), message)

  test("proves a rule whose limit is a constant and shows the constant in failures"):
    val src =
      """const Limit = 28000
        |flow slide(y: int) -> next: int
        |  @requires y >= 0 and y <= Limit
        |  @ensures result <= Limit
        |  next = if y + 5 > Limit then Limit else y + 5"""
    assert(unwrap(verify(src)).flows.nonEmpty)
    val message = failure(src.replace("then Limit", "then Limit + 1"))
    assert(message.contains("result <= Limit") && message.contains("result = 28001"), message)

  test("operators in flows mean the same as in contracts"):
    val src =
      """flow all(a: long, b: long, p: bool) -> out: bool
        |  @ensures result == ((a * 3 - -b != a + b) == p)
        |  out = (a * 3 - -b != a + b) == p
        |flow double(a: int) -> out: int
        |  @ensures result == a * 16
        |  b = a + a
        |  c = b + b
        |  d = c + c
        |  out = d + d
        |flow sum(n: int) -> out: int
        |  @requires n >= 0
        |  @ensures result == n
        |  @invariant i >= 0 and i <= n
        |  @decreases n - i
        |  out =
        |    loop (i = 0):
        |      if i < n then recur(i + 1) else yield i"""
    assertEquals(unwrap(verify(src)).flows.size, 3)

  test("proves mutable updates in statement branches"):
    val src =
      """flow clampTo(x: int, limit: int) -> out: int
        |  @requires limit >= 0
        |  @ensures result >= 0 and result <= limit
        |  @ensures x >= 0 and x <= limit implies result == x
        |  var out = x
        |  if out > limit:
        |    out := limit
        |  else if x < 0:
        |    out := 0"""
    assert(unwrap(verify(src)).flows.nonEmpty)
    val message = failure(src.replace("x < 0:", "x < -1:"))
    assert(message.contains("x = -1"), message)

  test("reports division as unsupported in proofs"):
    val message = failure(
      """flow half(a: int) -> out: int
        |  @ensures result <= a or a < 0
        |  out = a / 2"""
    )
    assert(message.contains("operator '/'"), message)

  test("reports a comparison of structs as unsupported in proofs"):
    val message = failure(
      """struct Point
        |  x: int
        |
        |flow same(a: Point, b: Point) -> out: bool
        |  @ensures result == true or result == false
        |  out = a == b"""
    )
    assert(message.contains("Unsupported verification of 'same'"), message)

  test("signed overflow fails exactly at both integer maxima and is excluded by a precondition"):
    for (tpe, min, max) <- List(
        ("int", Int.MinValue.toString, Int.MaxValue.toString),
        ("long", Long.MinValue.toString, Long.MaxValue.toString)
      )
    do
      val src =
        s"""flow inc(x: $tpe) -> $tpe
           |  @ensures result == x + 1
           |  inc = x + 1
           |flow Main(x: $tpe) -> y: $tpe
           |  @ensures result > x
           |  y = inc(x)""".stripMargin
      val message = failure(src)
      assert(message.contains(s"x = $max"), message)
      assert(message.contains(s"result = $min"), message)
      unwrap(verify(src.replace("  @ensures result >", s"  @requires x < $max\n  @ensures result >")))

  test("checks each precondition under the correct path and guards facts at the join"):
    val src =
      """flow onlyTrue(b: bool) -> int
        |  @requires b
        |  @ensures result == 7
        |  onlyTrue = 7
        |flow Main(flag: bool) -> y: int
        |  @ensures flag implies result == 7
        |  @ensures not flag implies result == 0
        |  y = if flag then onlyTrue(flag) else 0""".stripMargin
    assert(unwrap(verify(src)).flows.nonEmpty)
    val failing = failure(src.replace("onlyTrue(flag)", "onlyTrue(not flag)"))
    assert(failing.contains("onlyTrue precondition") && failing.contains("flag = true"), failing)
    val wrong = failure(src.replace("not flag implies result == 0", "result == 7"))
    assert(wrong.contains("flag = false") && wrong.contains("result = 0"), wrong)

  test("skips unreachable loops and uncontracted helpers, including short-circuited calls"):
    val src =
      """flow opaque() -> bool
        |  opaque = true
        |flow Main(flag: bool) -> result: bool
        |  @requires flag
        |  @ensures result
        |  result =
        |    if flag then
        |      do:
        |        b = flag or opaque()
        |        yield b
        |    else
        |      loop (i = true):
        |        yield i"""
    assert(unwrap(verify(src)).flows.nonEmpty)

  test("match and do regions retain branch-local facts and inline uncontracted flows"):
    val report = unwrap(
      verify(
        """flow copy(input: long) -> long
        |  @requires input == 1
        |  @ensures result == input
        |  copy = input
        |flow helper(x: long) -> y: long
        |  y = do:
        |    local = copy(x)
        |    yield local
        |flow Main(x: long) -> y: long
        |  @ensures result == x
        |  y =
        |    x match
        |      case 1: helper(x)
        |      default: x"""
      )
    )
    assertEquals(report.flows.map(_.name), List("copy", "Main"))

  test("a contract can depend on a flow that is declared later"):
    val src =
      """flow Main(n: int) -> r: int
        |  @ensures result == n + 1
        |  r = inc(n)
        |flow inc(x: int) -> y: int
        |  @ensures result == x + 1
        |  y = x + 1""".stripMargin
    assertEquals(unwrap(verify(src)).flows.map(_.name).toSet, Set("inc", "Main"))
    assert(failure(src.replace("y = x + 1", "y = x + 2")).contains("inc"))

  test("focus verifies dependencies first, with fresh results for nested and repeated calls"):
    val src =
      """flow inc(x: int) -> int
        |  @ensures result == x + 1
        |  inc = x + 1
        |flow twice(x: int) -> y: int
        |  @ensures result == x + 2
        |  y = inc(inc(x))
        |flow helper(x: int) -> y: int
        |  y = twice(x)
        |flow Main(n: int) -> r: int
        |  @ensures result == n + 5
        |  r = inc(helper(twice(n)))
        |flow unrelated() -> r: int
        |  @ensures false
        |  r = 0""".stripMargin
    val report = unwrap(verify(src, Some("Main")))
    assertEquals(report.flows.map(_.name), List("inc", "twice", "Main"))
    assert(failure(src).contains("unrelated"))
    val broken = verify(src.replace("x + 2", "x + 3"), Some("Main"))
    assert(render(expectFailure(broken)).contains("Flow twice"))

  test("checks requirements on contracted and precondition-only helper calls"):
    val src =
      """flow positive(x: int) -> y: int
        |  @requires x > 0
        |  @ensures result > 0
        |  y = x
        |flow Main(n: int) -> r: int
        |  @ensures result > 0
        |  r = positive(n)""".stripMargin
    assert(failure(src).contains("positive precondition"))
    assert(failure(src.replaceFirst("  @ensures result > 0", "")).contains("positive precondition"))
    unwrap(verify(src.replace("n: int) -> r: int", "n: int) -> r: int\n  @requires n >= 1")))

  test("rejects contradictory preconditions and impossible assumptions, even at a specific call"):
    val src =
      """flow f(x: int) -> int
        |  @requires x >= 0
        |  @ensures result == x
        |  f = x
        |flow Main(n: int) -> r: int
        |  @requires n >= 0
        |  @ensures result >= 0
        |  r = f(n)""".stripMargin
    for param <- List("x", "n") do
      val bad = src.replace(s"@requires $param >= 0", s"@requires $param >= 0\n  @requires $param < 0")
      assert(failure(bad).contains("Unsatisfiable preconditions"))
    assert(failure(src.replace("result == x", "result == x and result < 0")).contains("Flow f"))
    val impossible = src.replace("result == x", "result == x and x != 0").replace("f(n)", "f(0)")
    assert(failure(impossible).contains("Flow f"))

  test("establishes all preconditions in order without assuming later guarantees"):
    val src =
      """flow checked(x: int) -> int
        |  @requires x >= 0
        |  @requires x <= 100
        |  @ensures result == x
        |  @ensures result <= 100
        |  checked = x
        |flow Main(x: int) -> y: int
        |  @requires x >= 0
        |  @ensures result <= 100
        |  y = checked(x)""".stripMargin
    val diagnostic = failure(src)
    assert(diagnostic.contains("checked precondition x <= 100"), diagnostic)
    val valid = src.replace("  y = checked(x)", "  y = checked(100)")
    assertEquals(unwrap(verify(valid)).flows.last.obligations.size, 3)

  test("enum domain bounds include all and only real variants, even for fresh call results"):
    for size <- List(1, 2, 3, 6, 8, 9) do
      val names = (1 to size).map(i => s"V$i")
      val src =
        s"""enum Kind
           |  ${names.mkString("\n  ")}
           |flow choose(k: Kind) -> v: Kind
           |  @ensures true
           |  v = k
           |flow check(k: Kind) -> ok: bool
           |  @ensures k in {${names.mkString(", ")}}
           |  @ensures result
           |  ok = choose(k) in {${names.mkString(", ")}}""".stripMargin
      assert(unwrap(verify(src)).flows.nonEmpty)
      val message = failure(src.replace("@ensures k in", s"@ensures k != Kind.V$size\n  @ensures k in"))
      assert(message.contains(s"k = Kind.V$size"), message)

  test("flight policy mutations produce named witnesses for each independent rule"):
    val text = Files.readString(Path.of("examples/flight-control-system/domain.fz"))
    val policy = text.substring(text.indexOf("enum FlightStatus"), text.indexOf("struct FlightQuery"))
    val mutations = List(
      ("Cancelled: false", "Cancelled: toStatus in {Departed}", "Cancelled", "Departed", true),
      ("Landed: false", "Landed: toStatus in {Scheduled}", "Landed", "Scheduled", true),
      ("{Delayed, Departed, Cancelled}", "{Departed, Cancelled}", "Scheduled", "Delayed", false),
      ("Delayed: toStatus in {Departed", "Delayed: toStatus in {Delayed, Departed", "Delayed", "Delayed", true)
    )
    for (before, after, from, to, result) <- mutations do
      val message = failure(policy.replace(before, after))
      assert(message.contains(s"fromStatus = FlightStatus.$from"), message)
      assert(message.contains(s"toStatus = FlightStatus.$to"), message)
      assert(message.contains(s"result = $result"), message)
    // The contract deliberately leaves some pairs unspecified.
    unwrap(verify(policy.replace("{Departed, Cancelled}", "{Departed, Cancelled, InAir}")))

  test("verifies policies across distinct domains and integer results without assumptions"):
    assume(available, "Install Z3 to run the integration suite")
    for name <- List("verified-permissions", "verified-approval-limits") do
      val program = unwrap(Parser.parseProgramDef(Path.of(s"examples/$name.fz")))
      val report = unwrap(ProgramVerifier.verify(program, new Z3Verifier()))
      assertEquals(report.flows.head.obligations.size, 4)
