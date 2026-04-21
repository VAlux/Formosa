import http.{ChatCompletionResponseParser, TokenUsage}

class ChatCompletionResponseParserSuite extends munit.FunSuite:

  test("parses openai-compatible usage including reasoning tokens"):
    val body =
      """{
        |  "model": "gpt-5.4",
        |  "choices": [
        |    {
        |      "message": {
        |        "content": "int add1(int x) { return x + 1; }"
        |      }
        |    }
        |  ],
        |  "usage": {
        |    "prompt_tokens": 42,
        |    "completion_tokens": 17,
        |    "completion_tokens_details": {
        |      "reasoning_tokens": 9
        |    }
        |  }
        |}""".stripMargin

    val result = ChatCompletionResponseParser.parseOpenAICompatible(
      body = body,
      fallbackModel = "fallback-model",
      provider = "openai-compatible"
    )

    assertEquals(result.content, "int add1(int x) { return x + 1; }")
    assertEquals(result.provider, "openai-compatible")
    assertEquals(result.model, "gpt-5.4")
    assertEquals(result.usage, TokenUsage(inputTokens = 42, outputTokens = 17, reasoningTokens = 9))
    assertEquals(result.usage.totalTokens, 59)

  test("defaults missing usage fields to zero and falls back to configured model"):
    val body =
      """{
        |  "choices": [
        |    {
        |      "message": {
        |        "content": "ok"
        |      }
        |    }
        |  ]
        |}""".stripMargin

    val result = ChatCompletionResponseParser.parseOpenAICompatible(
      body = body,
      fallbackModel = "configured-model",
      provider = "azure-openai"
    )

    assertEquals(result.model, "configured-model")
    assertEquals(result.provider, "azure-openai")
    assertEquals(result.usage, TokenUsage.Zero)
