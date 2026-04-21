import entrypoint.Core
import http.{ChatMessage, CompletionClient, CompletionResult, TokenUsage}
import lang.compiler.TestRunner
import lang.parser.Parser

import java.nio.file.Files

class TestRunnerSuite extends munit.FunSuite:

  private val stubClient = new CompletionClient:
    override def complete(messages: Seq[ChatMessage], temperature: Double): CompletionResult =
      sys.error("Completion client should not be used by flow tests")

  private def core: Core =
    Core(
      client = stubClient,
      timeoutSeconds = 10,
      buildArtifacts = false,
      providerSelections = Map.empty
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
    val program = Parser.parseProgramDef(file)
    TestRunner.run(core)(program)

  test("fails when a flow test reaches a fluid block dependency"):
    val program = Parser.parseProgramDef(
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
    )

    val err = intercept[RuntimeException](TestRunner.run(core)(program))
    assert(err.getMessage.contains("fluid block 'add1'"))
