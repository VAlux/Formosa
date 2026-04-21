package versioning.cas

import http.TokenUsage
import ujson.{Obj, Value}

final case class ToolchainMetadata(clang: String):
  def asJson: Value = Obj("clang" -> clang)

object ToolchainMetadata:
  val System: ToolchainMetadata = ToolchainMetadata(clang = "system")

final case class LlmUsageMetadata(
    provider: String,
    model: String,
    temperature: Double,
    attempts: Int,
    usage: TokenUsage
):
  def asJson: Value =
    Obj(
      "provider" -> provider,
      "model" -> model,
      "temperature" -> temperature,
      "attempts" -> attempts,
      "usage" -> Obj(
        "inputTokens" -> usage.inputTokens,
        "outputTokens" -> usage.outputTokens,
        "reasoningTokens" -> usage.reasoningTokens,
        "totalTokens" -> usage.totalTokens
      )
    )

final case class BlockVersionMetadata(
    toolchain: ToolchainMetadata,
    llm: Option[LlmUsageMetadata]
):
  def asJson: Obj =
    val base = Obj("toolchain" -> toolchain.asJson)
    llm.foreach(metadata => base("llm") = metadata.asJson)
    base
