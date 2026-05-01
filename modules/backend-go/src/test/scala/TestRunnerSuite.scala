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
    val file = Files.createTempFile("formosa-test-runner-", ".md")
    Files.writeString(file, contents)
    file

  test("runs tests for a pure flow that is not reachable from Main"):
    val file = writeTempProgram(
      """@import std/foundation.md
        |
        |### Flow: helper(n: int) -> result: int
        |result = clamp(add(n, 3), 0, 10)
        |
        |#### Tests
        |
        |##### clamps after addition
        |expect helper(4) == 7
        |
        |##### clamps upper bound
        |expect helper(9) == 10
        |""".stripMargin
    )
    val program = unwrap(Parser.parseProgramDef(file))
    unwrap(TestRunner.run(core)(program))

  test("fails when a flow test reaches a fluid block dependency"):
    val program = unwrap(Parser.parseProgramDef(
      """### add1(x: int) -> result: int
        |Returns x plus one.
        |
        |#### Tests
        |
        |##### self check
        |expect add1(1) == 2
        |
        |### Flow: helper(n: int) -> result: int
        |result = add1(n)
        |
        |#### Tests
        |
        |##### depends on fluid block
        |expect helper(1) == 2
        |""".stripMargin
    ))

    val report = expectFailure(TestRunner.run(core)(program))
    assert(render(report).contains("fluid block 'add1'"), render(report))

  test("runs tests for bundled concatString when each call reuses the previous result"):
    val file = writeTempProgram(
      """@import std/foundation.md
        |
        |### Flow: helper() -> result: string
        |step1 = concatString("form", "osa")
        |step2 = concatString(step1, "-")
        |step3 = concatString(step2, "lang")
        |result = concatString("[", step3)
        |
        |#### Tests
        |
        |##### reuses prior concat results safely
        |expect helper() == "[formosa-lang"
        |""".stripMargin
    )
    val program = unwrap(Parser.parseProgramDef(file))
    unwrap(TestRunner.run(core)(program))

  test("aggregates failures across multiple tested flows"):
    val program = unwrap(Parser.parseProgramDef(
      """### add1(x: int) -> result: int
        |Returns x plus one.
        |
        |### Flow: helperA(n: int) -> result: int
        |result = add1(n)
        |
        |#### Tests
        |
        |##### helper a
        |expect helperA(1) == 2
        |
        |### Flow: helperB(n: int) -> result: int
        |result = add1(n)
        |
        |#### Tests
        |
        |##### helper b
        |expect helperB(1) == 2
        |""".stripMargin
    ))

    val report = expectFailure(TestRunner.run(core)(program))
    assertEquals(report.diagnostics.size, 2)
    assert(report.diagnostics.forall(_.message.contains("fluid block 'add1'")), render(report))
