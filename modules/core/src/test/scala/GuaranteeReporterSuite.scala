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
      required: List[String] = Nil,
      inspect: lang.BlockDef => BlockEvidence = _ => BlockEvidence()
  ): GuaranteeReport =
    val program = unwrap(Parser.parseProgramDef(source.stripMargin))
    unwrap(GuaranteeReporter.collect(program, "example.fz", verifier, required, inspect = inspect))

  private def named(result: GuaranteeReport) = result.callables.map(c => c.name -> c).toMap

  private val shared =
    """block copy(x: int) -> int
      |  @ensures result == x
      |  Copy x.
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

  test("each caller inherits only assumptions used in its own proof, including reused proofs"):
    val result = report(shared, required = List("independent"))
    val calls = named(result)
    assert(result.success)
    assertEquals(
      result.callables.map(_.name),
      List("Main", "copy", "independent", "inlineCopy", "left", "right", "shared")
    )
    for name <- List("Main", "left", "right", "shared") do
      assertEquals(calls(name).assumptions, List("copy"))
      assertEquals(calls(name).status, Conditional)
    assertEquals(calls("copy").status, Assumed)
    assertEquals(calls("independent").assumptions, Nil)
    assertEquals(calls("independent").status, Proven)
    assertEquals(calls("inlineCopy").status, Unchecked)
    assertEquals(calls("Main").tests.names, List("example"))
    assert(!calls("Main").tests.confirmed)
    assertEquals(result.summary(Conditional), 4)

  test("missing, unreachable, unchecked and conditional requirements each fail independently"):
    val requested = List("independent", "unknown", "unused", "inlineCopy", "Main")
    val result = report(shared, required = requested)
    assert(!result.success)
    assertEquals(result.requirements.map(_.name), requested)
    assertEquals(result.requirements.map(_.satisfied), List(true, false, false, false, false))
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
        |  <p>${title()}</p>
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

  test("a failed replay keeps the assumption and matching harness evidence"):
    val verifier = new Verifier:
      def verify(vc: VerificationCondition) =
        if vc.callable == "Block copy" then Right(VerificationResult.Counterexample(Map("x" -> "3", "result" -> "0")))
        else passing.verify(vc)
    val result = report(
      shared,
      verifier,
      inspect = block =>
        val ir = unwrap(BlockImplementation.parse(block, "return 0"))
        BlockEvidence(Inspection.Matching(ir), Some(EvidenceState.Matching))
    )
    val calls = named(result)
    assert(!result.success)
    assertEquals(calls("Main").assumptions, List("copy"))
    assertEquals(calls("copy").status, Failed)
    assert(calls("copy").tests.confirmed)
    assertEquals(calls("copy").proof.flatMap(_.replay), Some(PropertyOutcome.Failed))

  test("test evidence without a full proof never satisfies a proof requirement"):
    val result = report(
      """block copy(x: int) -> int
        |  Copy x.
        |  test zero
        |    expect copy(0) == 0
        |flow Main(x: int) -> r: int
        |  r = copy(x)""",
      required = List("copy"),
      inspect = _ => BlockEvidence(harness = Some(EvidenceState.Matching))
    )
    assertEquals(named(result)("copy").status, Tested)
    assert(!result.success)

  test("a failed call precondition leaves later call requirements and the caller's postcondition unchecked"):
    val verifier = new Verifier:
      def verify(vc: VerificationCondition) =
        if vc.description.contains("precondition x > 0") then Right(VerificationResult.Counterexample(Map("x" -> "0")))
        else passing.verify(vc)
    val result = report(
      """block positive(x: int) -> int
        |  @requires x > 0
        |  @requires x < 10
        |  @ensures result == x
        |  Copy x.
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
