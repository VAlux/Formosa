package lang.compiler

import http.{ChatMessage, CompletionClient, CompletionResult, TokenUsage}
import lang.parser.Parser
import lang.source.SourceTemplateEngine
import logging.Logger
import testsupport.TestSupport.*

import scala.concurrent.{Await, ExecutionContext}
import scala.concurrent.duration.*

class LLMCompilerSuite extends munit.FunSuite:

  given ExecutionContext = ExecutionContext.global

  test("renderValidationFailure includes stderr and stdout sections"):
    val rendered = LLMCompiler.renderValidationFailure(
      ClangCompiler.CompileResult(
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
              content = "int add1(int x) { return x + 2; }",
              usage = TokenUsage.Zero,
              provider = "openai-compatible",
              model = "gpt-5.4"
            )
          case 2 =>
            CompletionResult(
              content = "int add1(int x) { return x + 1; }",
              usage = TokenUsage.Zero,
              provider = "openai-compatible",
              model = "gpt-5.4"
            )
          case _ => fail("unexpected extra retry")

    val compiler = new LLMCompiler(client)
    val generated = unwrap(Await.result(Crystalliser.crystallise(blockDef, compiler), 30.seconds))

    assert(generated.cSource.contains("x + 1"))
    val retryMessage = retryMessages.headOption.getOrElse(fail("expected retry prompt"))
    assert(retryMessage.contains("The previous implementation failed validation:"))
    assert(retryMessage.contains("stdout:"))
    assert(retryMessage.contains("FAIL add1 :: adds one :: expect add1(1) == 2"))

  test("compiler strips echoed includes and typedefs before validating struct blocks"):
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
            """#include <stdint.h>
              |typedef struct {
              |  const char* taskInput;
              |} TodoDomIds;
              |
              |const char* renderTodoShell(TodoDomIds ids) {
              |  return "ok";
              |}""".stripMargin,
          usage = TokenUsage.Zero,
          provider = "openai-compatible",
          model = "gpt-5.4"
        )

    val compiler = new LLMCompiler(client)
    val generated = unwrap(Await.result(Crystalliser.crystallise(blockDef, compiler, structs = parsed.structs), 30.seconds))

    assert(generated.cSource.contains("""const char* renderTodoShell(TodoDomIds ids)"""))
    assertEquals(generated.cSource.split("typedef struct").length - 1, 1)
    assert(!generated.cSource.contains(";#include"))

  test("shared type boilerplate stripper removes repeated typedefs after types header"):
    val parsed = unwrap(Parser.parseProgramDef(
      """## Struct: FlightStatuses
        |- scheduled: string
        |- delayed: string
        |
        |## Struct: AppText
        |- appName: string
        |""".stripMargin
    ))
    val typedefs = SourceTemplateEngine.renderStructTypedefs(parsed.structs)
    val source =
      """#include "types.h"
        |#include <stdio.h>
        |typedef struct {
        |  const char* appName;
        |} AppText;
        |typedef struct {
        |  const char* scheduled;
        |  const char* delayed;
        |} FlightStatuses;
        |
        |void printBanner(AppText text, int32_t port) {
        |  printf("%s %d\n", text.appName, port);
        |}
        |""".stripMargin

    val stripped = LLMCompiler.stripKnownBoilerplate(source, typedefs)

    assert(stripped.startsWith("""void printBanner(AppText text, int32_t port)"""), stripped)
    assert(!stripped.contains("typedef struct"), stripped)

  test("compiler strips leading known typedefs even when the model reformats them"):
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
            """#include <stdio.h>
              |typedef struct TodoDomIds {
              |  const char* taskInput;
              |} TodoDomIds;
              |
              |const char* renderTodoShell(TodoDomIds ids) {
              |  return "ok";
              |}""".stripMargin,
          usage = TokenUsage.Zero,
          provider = "openai-compatible",
          model = "gpt-5.4"
        )

    val compiler = new LLMCompiler(client)
    val generated = unwrap(Await.result(Crystalliser.crystallise(blockDef, compiler, structs = parsed.structs), 30.seconds))

    assert(generated.cSource.contains("""const char* renderTodoShell(TodoDomIds ids)"""))
    assertEquals(generated.cSource.split("typedef struct").length - 1, 1)
