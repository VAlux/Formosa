package http

final case class TokenUsage(
    inputTokens: Int,
    outputTokens: Int,
    reasoningTokens: Int
):
  def totalTokens: Int = inputTokens + outputTokens

  def +(other: TokenUsage): TokenUsage =
    TokenUsage(
      inputTokens = inputTokens + other.inputTokens,
      outputTokens = outputTokens + other.outputTokens,
      reasoningTokens = reasoningTokens + other.reasoningTokens
    )

object TokenUsage:
  val Zero: TokenUsage = TokenUsage(0, 0, 0)

final case class CompletionResult(
    content: String,
    usage: TokenUsage,
    provider: String,
    model: String
)

trait CompletionClient:
  def complete(messages: Seq[ChatMessage], temperature: Double = 2.0): CompletionResult
