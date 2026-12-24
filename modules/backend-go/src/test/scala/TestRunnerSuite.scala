import entrypoint.Core
import _root_.backend.go.GoBackend
import http.{ChatMessage, CompletionClient, CompletionResult, TokenUsage}
import lang.compiler.TestRunner
import lang.parser.Parser

import java.nio.file.Files
import testsupport.TestSupport.*

class TestRunnerSuite extends munit.FunSuite:

  private val stubClient = new CompletionClient:
    override def complete(messages: Seq[ChatMessage], temperature: Double): CompletionResult =
      sys.error("Completion client should not be used by flow tests")

  private def core: Core =
    Core(
      client = stubClient,
      timeoutSeconds = 10,
      buildArtifacts = false,
      backend = GoBackend
    )

  private def writeTempProgram(contents: String) =
    val file = Files.createTempFile("formosa-test-runner-", ".fz")
    Files.writeString(file, contents)
    file

  test("runs tests for a pure flow that is not reachable from Main"):
    val file = writeTempProgram(
      """@import std/foundation.fz
        |
        |flow helper(n: int) -> result: int
        |  result = clamp(add(n, 3), 0, 10)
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

  test("fails when a flow test reaches a fluid block dependency"):
    val program = unwrap(Parser.parseProgramDef(
      """block add1(x: int) -> result: int
        |  Returns x plus one.
        |
        |  test self check
        |    expect add1(1) == 2
        |
        |flow helper(n: int) -> result: int
        |  result = add1(n)
        |
        |  test depends on fluid block
        |    expect helper(1) == 2
        |""".stripMargin
    ))

    val report = expectFailure(TestRunner.run(core)(program))
    assert(render(report).contains("fluid block 'add1'"), render(report))

  test("runs tests for bundled concatString when each call reuses the previous result"):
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
      """block add1(x: int) -> result: int
        |  Returns x plus one.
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
    assert(report.diagnostics.forall(_.message.contains("fluid block 'add1'")), render(report))

  test("the compiled flight policy agrees with all 36 decisions, including pairs outside the proof"):
    val text = Files.readString(java.nio.file.Path.of("examples/flight-control-system/domain.fz"))
    val policy = text.substring(text.indexOf("enum FlightStatus"), text.indexOf("block filterFlightsJson"))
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
