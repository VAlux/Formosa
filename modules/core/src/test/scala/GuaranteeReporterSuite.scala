import lang.parser.Parser
import lang.verification.*
import lang.verification.GuaranteeStatus.*
import testsupport.TestSupport.*

class GuaranteeReporterSuite extends munit.FunSuite:
  private val passing = new Verifier:
    def verify(vc: VerificationCondition) =
      if vc.goal == Predicate.Truth(false) then Right(VerificationResult.Counterexample(Map.empty))
      else Right(VerificationResult.Proven)

  private def report(
      source: String,
      verifier: Verifier = passing,
      required: List[String] = Nil
  ): GuaranteeReport =
    val program = unwrap(Parser.parseProgramDef(source.stripMargin))
    unwrap(GuaranteeReporter.collect(program, "example.fz", verifier, required))

  private def named(result: GuaranteeReport) = result.callables.map(c => c.name -> c).toMap

  private val shared =
    """flow copy(x: int) -> r: int
      |  @ensures result == x
      |  r = x
      |  test zero
      |    expect copy(0) == 0
      |flow inlineCopy(x: int) -> r: int
      |  r = copy(x)
      |flow shared(x: int) -> r: int
      |  @ensures result == x
      |  r = inlineCopy(x)
      |flow left(x: int) -> r: int
      |  @ensures result == x
      |  r = shared(shared(x))
      |flow right(x: int) -> r: int
      |  @ensures result == x
      |  r = shared(x)
      |flow independent(x: int) -> r: int
      |  @ensures result == x
      |  r = x
      |flow unused() -> r: int
      |  @ensures false
      |  r = 4
      |flow Main(x: int) -> r: int
      |  @ensures result == x
      |  r = independent(left(right(x)))
      |  test example
      |    expect Main(4) == unused()"""

  test("shared flow proofs propagate without assumptions"):
    val result = report(shared, required = List("independent"))
    val calls = named(result)
    assert(result.success)
    assertEquals(
      result.callables.map(_.name),
      List("Main", "copy", "independent", "inlineCopy", "left", "right", "shared")
    )
    for name <- List("Main", "left", "right", "shared") do
      assertEquals(calls(name).assumptions, Nil)
      assertEquals(calls(name).status, Proven)
    assertEquals(calls("copy").status, Proven)
    assertEquals(calls("independent").assumptions, Nil)
    assertEquals(calls("independent").status, Proven)
    assertEquals(calls("inlineCopy").status, Unchecked)
    assertEquals(calls("Main").tests.names, List("example"))
    assert(!calls("Main").tests.confirmed)
    assertEquals(result.summary(Conditional), 0)

  test("missing, unreachable, unchecked and proven requirements each fail independently"):
    val requested = List("independent", "unknown", "unused", "inlineCopy", "Main")
    val result = report(shared, required = requested)
    assert(!result.success)
    assertEquals(result.requirements.map(_.name), requested)
    assertEquals(result.requirements.map(_.satisfied), List(true, false, false, false, true))
    assert(result.requirements(2).reason.exists(_.contains("unreachable")))

  test("the first failed clause preserves earlier successes, skipped clauses and independent proofs"):
    val checker = new Verifier:
      def verify(vc: VerificationCondition) =
        if vc.description == "result == 5" then Right(VerificationResult.Counterexample(Map("result" -> "4")))
        else passing.verify(vc)
    val result = report(
      """flow broken() -> r: int
        |  @ensures result >= 0
        |  @ensures result == 5
        |  @ensures result <= 10
        |  r = 4
        |flow good() -> r: int
        |  @ensures result == 2
        |  r = 2
        |flow Main() -> r: int
        |  @ensures result == 2
        |  _ = broken()
        |  r = good()""",
      checker
    )
    val calls = named(result)
    val props = calls("broken").properties
    assertEquals(props.map(_.outcome), List(PropertyOutcome.Proven, PropertyOutcome.Failed, PropertyOutcome.Unchecked))
    assertEquals(props(1).counterexample, Some(Map("result" -> "4")))
    assertEquals(props(1).source.map(_.line), Some(3))
    assertEquals(calls("broken").status, Failed)
    assertEquals(calls("good").status, Proven)
    assertEquals(calls("Main").status, Inconclusive)
    assertEquals(calls("Main").properties.last.outcome, PropertyOutcome.Unchecked)
    assert(!result.success)

  test("missing proof support or timeouts never count as disproof or success"):
    val timeout = new Verifier:
      def verify(vc: VerificationCondition) = Right(VerificationResult.Unknown("timed out"))
    val result = report("flow Main() -> r: int\n  @ensures result == 1\n  r = 1", timeout)
    assert(!result.success)
    assertEquals(result.callables.head.status, Inconclusive)
    assert(result.callables.head.properties.head.message.exists(_.contains("timed out")))
    val unsupported = report("flow Main(x: string) -> r: int\n  @ensures result == 1\n  r = 1")
    assertEquals(unsupported.callables.head.status, Inconclusive)
    assert(unsupported.diagnostics.head.message.contains("type string"))

  test("reachable generated callables and builtins are trusted and static asset edges are retained"):
    val calls = named(
      report(
        """struct Item
        |  @derives json as encode, decode
        |  price: int
        |builtin nowMs() -> result: long
        |  @effects time.now
        |  Return current time.
        |static asset title() -> body: string
        |  @content-type text/html
        |  Title
        |static asset page() -> body: string
        |  @content-type text/html
        |  <p>{{ title() }}</p>
        |flow Main() -> body: string
        |  _ = nowMs()
        |  _ = encode({ price = 4 })
        |  body = page()"""
      )
    )
    assertEquals(calls.keySet, Set("Main", "encode", "nowMs", "page", "title"))
    assertEquals(calls("page").dependencies, List("title"))
    assertEquals(calls("encode").status, Trusted)
    assertEquals(calls("encode").origin, "compiler")
    assertEquals(calls("nowMs").status, Trusted)
    assertEquals(calls("nowMs").effects, List("time.now"))
    assertEquals(calls("Main").status, Unchecked)

  test("a failed call precondition leaves later call requirements and the caller's postcondition unchecked"):
    val verifier = new Verifier:
      def verify(vc: VerificationCondition) =
        if vc.description.contains("precondition x > 0") then Right(VerificationResult.Counterexample(Map("x" -> "0")))
        else passing.verify(vc)
    val result = report(
      """flow positive(x: int) -> r: int
        |  @requires x > 0
        |  @requires x < 10
        |  @ensures result == x
        |  r = x
        |flow Main(x: int) -> r: int
        |  @ensures result == x
        |  r = positive(x)""",
      verifier
    )
    val main = named(result)("Main")
    assertEquals(main.status, Failed)
    assertEquals(
      main.properties.map(_.kind),
      List(PropertyKind.Precondition, PropertyKind.Precondition, PropertyKind.Ensures)
    )
    assertEquals(
      main.properties.map(_.outcome),
      List(PropertyOutcome.Failed, PropertyOutcome.Unchecked, PropertyOutcome.Unchecked)
    )
