import http.{CompletionResult, TokenUsage}
import lang.Port
import lang.compiler.{CrystallizationBlockOrigin, CrystallizationMiddlewareChain, TokenUsageMiddleware}
import lang.model.{BlockDef, EffectSet, FormosaType}
import scala.concurrent.ExecutionContext
import testsupport.TestSupport.*

class TokenUsageMiddlewareSuite extends munit.FunSuite:

  given ExecutionContext = ExecutionContext.global

  private def block(name: String): BlockDef =
    BlockDef(
      name = name,
      inputs = List(Port("x", FormosaType.Int32)),
      output = Port("result", FormosaType.Int32),
      description = s"block $name",
      tests = Nil,
      inferredEffects = EffectSet.empty
    )

  test("aggregates token usage per block and per run while preserving skipped blocks"):
    val generated = block("generated")
    val cached = block("cached")
    val bundled = block("bundled")
    val middleware = new TokenUsageMiddleware

    middleware.onRunStarted(Seq(generated, cached, bundled))
    middleware.onBlockStarted(generated)
    middleware.onLlmCallCompleted(
      generated,
      attempt = 1,
      result = CompletionResult("first", TokenUsage(11, 7, 3), "openai-compatible", "gpt-5.4"),
      temperature = 0.2
    )
    middleware.onLlmCallCompleted(
      generated,
      attempt = 2,
      result = CompletionResult("second", TokenUsage(5, 4, 2), "openai-compatible", "gpt-5.4"),
      temperature = 0.2
    )

    val persistedReport = middleware.blockReport("generated").getOrElse(fail("expected generated block report"))
    assertEquals(persistedReport.attempts, 2)
    assertEquals(persistedReport.usage, TokenUsage(16, 11, 5))
    assertEquals(persistedReport.origin, CrystallizationBlockOrigin.Generated)
    assertEquals(persistedReport.llm.map(_.model), Some("gpt-5.4"))

    middleware.onBlockFinished(generated, CrystallizationBlockOrigin.Generated)
    middleware.onBlockFinished(cached, CrystallizationBlockOrigin.CacheHit)
    middleware.onBlockFinished(bundled, CrystallizationBlockOrigin.Bundled)

    val report = middleware.runReport.getOrElse(fail("expected run report"))
    assertEquals(report.generatedCount, 1)
    assertEquals(report.cachedCount, 1)
    assertEquals(report.bundledCount, 1)
    assertEquals(report.blocks.map(_.blockName), List("generated", "cached", "bundled"))
    assertEquals(report.totals, TokenUsage(16, 11, 5))

    val cachedReport = report.blocks.find(_.blockName == "cached").getOrElse(fail("expected cached block report"))
    assertEquals(cachedReport.usage, TokenUsage.Zero)
    assertEquals(cachedReport.attempts, 0)

  test("llm compiler emits usage events for each retry"):
    val blockDef = unwrap(
      lang.parser.Parser.parseProgramDef(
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

    val client = new http.CompletionClient:
      private var calls = 0

      override def complete(messages: Seq[http.ChatMessage], temperature: Double): CompletionResult =
        calls = calls + 1
        calls match
          case 1 =>
            CompletionResult(
              content = "func add1(x int32) int32 { return x + 2 }",
              usage = TokenUsage(30, 10, 6),
              provider = "openai-compatible",
              model = "gpt-5.4"
            )
          case 2 =>
            CompletionResult(
              content = "func add1(x int32) int32 { return x + 1 }",
              usage = TokenUsage(18, 8, 4),
              provider = "openai-compatible",
              model = "gpt-5.4"
            )
          case _ => fail("unexpected extra retry")

    val middleware = new TokenUsageMiddleware
    val chain = CrystallizationMiddlewareChain(List(middleware))
    val compiler = lang.compiler.LLMCompiler(client, chain)

    middleware.onRunStarted(Seq(blockDef))
    middleware.onBlockStarted(blockDef)
    unwrap(scala.concurrent.Await.result(
      lang.compiler.Crystalliser.crystallise(blockDef, compiler),
      scala.concurrent.duration.DurationInt(30).seconds
    ))
    middleware.onBlockFinished(blockDef, CrystallizationBlockOrigin.Generated)

    val report = middleware.runReport.getOrElse(fail("expected run report"))
    val blockReport = report.blocks.headOption.getOrElse(fail("expected one block report"))
    assertEquals(blockReport.attempts, 2)
    assertEquals(blockReport.usage, TokenUsage(48, 18, 10))
