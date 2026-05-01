package lang.compiler

import http.{ChatMessage, CompletionClient, CompletionResult, TokenUsage}
import lang.parser.Parser
import _root_.backend.go.source.GoSourceTemplateEngine
import logging.Logger
import testsupport.TestSupport.*

import scala.concurrent.{Await, ExecutionContext}
import scala.concurrent.duration.*

class LLMCompilerSuite extends munit.FunSuite:

  given ExecutionContext = ExecutionContext.global

  test("renderValidationFailure includes stderr and stdout sections"):
    val rendered = LLMCompiler.renderValidationFailure(
      GoToolchain.CompileResult(
        exitCode = 1,
        stdout = "FAIL add1 :: adds one :: expect add1(1) == 2",
        stderr = "harness compilation failed"
      )
    )

    assertEquals(
      rendered,
      """stderr:
        |  harness compilation failed
        |stdout:
        |  FAIL add1 :: adds one :: expect add1(1) == 2""".stripMargin
    )

  test("retry prompt includes harness failure output from the previous attempt"):
    Logger.setLevel(Logger.Level.Error)

    val blockDef = unwrap(
      Parser.parseProgramDef(
        """### add1(x: int) -> result: int
          |Returns x plus one.
          |
          |#### Tests
          |
          |##### adds one
          |expect add1(1) == 2
          |""".stripMargin
      )
    ).blocks
      .headOption
      .getOrElse(fail("expected parsed block"))

    val retryMessages = collection.mutable.ArrayBuffer.empty[String]

    val client = new CompletionClient:
      private var calls = 0

      override def complete(messages: Seq[ChatMessage], temperature: Double): CompletionResult =
        calls = calls + 1
        if calls == 2 then retryMessages += messages.last.content

        calls match
          case 1 =>
            CompletionResult(
              content = "func add1(x int32) int32 { return x + 2 }",
              usage = TokenUsage.Zero,
              provider = "openai-compatible",
              model = "gpt-5.4"
            )
          case 2 =>
            CompletionResult(
              content = "func add1(x int32) int32 { return x + 1 }",
              usage = TokenUsage.Zero,
              provider = "openai-compatible",
              model = "gpt-5.4"
            )
          case _ => fail("unexpected extra retry")

    val compiler = new LLMCompiler(client)
    val generated = unwrap(Await.result(Crystalliser.crystallise(blockDef, compiler), 30.seconds))

    assert(generated.goSource.contains("x + 1"))
    val retryMessage = retryMessages.headOption.getOrElse(fail("expected retry prompt"))
    assert(retryMessage.contains("The previous implementation failed validation:"))
    assert(retryMessage.contains("stdout:"))
    assert(retryMessage.contains("FAIL add1 :: adds one :: expect add1(1) == 2"))

  test("compiler strips echoed package imports and type definitions before validating struct blocks"):
    Logger.setLevel(Logger.Level.Error)

    val parsed = unwrap(Parser.parseProgramDef(
      """## Struct: TodoDomIds
        |- taskInput: string
        |
        |### renderTodoShell(ids: TodoDomIds) -> body: string
        |Returns the literal ok string.
        |
        |#### Tests
        |
        |##### returns ok
        |expect renderTodoShell(ids={"taskInput":"task-input"}) == "ok"
        |""".stripMargin
    ))
    val blockDef = parsed.blocks.headOption.getOrElse(fail("expected parsed block"))

    val client = new CompletionClient:
      override def complete(messages: Seq[ChatMessage], temperature: Double): CompletionResult =
        CompletionResult(
          content =
            """package main
              |
              |import "fmt"
              |
              |type TodoDomIds struct {
              |  TaskInput string `json:"taskInput"`
              |}
              |
              |func renderTodoShell(ids TodoDomIds) string {
              |  _ = fmt.Sprintf
              |  return "ok"
              |}""".stripMargin,
          usage = TokenUsage.Zero,
          provider = "openai-compatible",
          model = "gpt-5.4"
        )

    val compiler = new LLMCompiler(client)
    val generated = unwrap(Await.result(Crystalliser.crystallise(blockDef, compiler, structs = parsed.structs), 30.seconds))

    assert(generated.goSource.contains("""func renderTodoShell(ids TodoDomIds) string"""))
    assert(!generated.goSource.contains("type TodoDomIds struct"))
    assert(!generated.goSource.contains("package main\n\npackage main"))

  test("shared type boilerplate stripper removes repeated Go type definitions after package/import boilerplate"):
    val parsed = unwrap(Parser.parseProgramDef(
      """## Struct: FlightStatuses
        |- scheduled: string
        |- delayed: string
        |
        |## Struct: AppText
        |- appName: string
        |""".stripMargin
    ))
    val typeDefs = GoSourceTemplateEngine.renderTypeDefinitions(parsed.structs)
    val source =
      """package main
        |
        |import "fmt"
        |
        |type AppText struct {
        |  AppName string `json:"appName"`
        |}
        |
        |type FlightStatuses struct {
        |  Scheduled string `json:"scheduled"`
        |  Delayed string `json:"delayed"`
        |}
        |
        |func printBanner(text AppText, port int32) {
        |  fmt.Printf("%s %d\n", text.AppName, port)
        |}
        |""".stripMargin

    val stripped = LLMCompiler.stripKnownBoilerplate(source, typeDefs)

    assert(stripped.startsWith("""func printBanner(text AppText, port int32)"""), stripped)
    assert(!stripped.contains("type AppText struct"), stripped)
    assert(!stripped.contains("type FlightStatuses struct"), stripped)

  test("compiler strips leading known Go type definitions even when the model reformats them"):
    Logger.setLevel(Logger.Level.Error)

    val parsed = unwrap(Parser.parseProgramDef(
      """## Struct: TodoDomIds
        |- taskInput: string
        |
        |### renderTodoShell(ids: TodoDomIds) -> body: string
        |Returns the literal ok string.
        |
        |#### Tests
        |
        |##### returns ok
        |expect renderTodoShell(ids={"taskInput":"task-input"}) == "ok"
        |""".stripMargin
    ))
    val blockDef = parsed.blocks.headOption.getOrElse(fail("expected parsed block"))

    val client = new CompletionClient:
      override def complete(messages: Seq[ChatMessage], temperature: Double): CompletionResult =
        CompletionResult(
          content =
            """package main
              |
              |type TodoDomIds struct { TaskInput string `json:"taskInput"` }
              |
              |func renderTodoShell(ids TodoDomIds) string {
              |  return "ok"
              |}""".stripMargin,
          usage = TokenUsage.Zero,
          provider = "openai-compatible",
          model = "gpt-5.4"
        )

    val compiler = new LLMCompiler(client)
    val generated = unwrap(Await.result(Crystalliser.crystallise(blockDef, compiler, structs = parsed.structs), 30.seconds))

    assert(generated.goSource.contains("""func renderTodoShell(ids TodoDomIds) string"""))
    assert(!generated.goSource.contains("type TodoDomIds struct"))
