package http

import ujson.Value

object ChatCompletionResponseParser:

  def parseOpenAICompatible(body: String, fallbackModel: String, provider: String): CompletionResult =
    val responseJson = ujson.read(body)
    val usage = parseUsage(responseJson)
    val model = responseJson.obj.get("model").map(_.str).getOrElse(fallbackModel)
    val content = responseJson("choices")(0)("message")("content").str
    CompletionResult(content = content, usage = usage, provider = provider, model = model)

  private def parseUsage(responseJson: Value): TokenUsage =
    val usage = responseJson.obj.get("usage")

    val inputTokens = usage.flatMap(_.obj.get("prompt_tokens")).map(_.num.toInt).getOrElse(0)
    val outputTokens = usage.flatMap(_.obj.get("completion_tokens")).map(_.num.toInt).getOrElse(0)
    val reasoningTokens =
      usage
        .flatMap(_.obj.get("completion_tokens_details"))
        .flatMap(_.obj.get("reasoning_tokens"))
        .map(_.num.toInt)
        .getOrElse(0)

    TokenUsage(
      inputTokens = inputTokens,
      outputTokens = outputTokens,
      reasoningTokens = reasoningTokens
    )
