package http

import logging.Logger
import ujson.{Arr, Num, Obj, Str}

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets
import java.time.Duration

final case class OpenAIClientConfig(
    baseUrl: String,
    apiKey: String,
    model: String,
    timeoutSeconds: Int
)

final case class ChatMessage(role: String, content: String):
  def asJson() = Obj("role" -> role, "content" -> content)

final class OpenAIApiClient(config: OpenAIClientConfig) extends CompletionClient:
  private val providerName = "openai-compatible"
  private val http = HttpClient
    .newBuilder()
    .connectTimeout(Duration.ofSeconds(config.timeoutSeconds))
    .build()

  def complete(messages: Seq[ChatMessage], temperature: Double = 2.0): CompletionResult =
    val payload = Obj(
      "model" -> Str(config.model),
      "messages" -> Arr.from(messages.map(_.asJson())),
      "temperature" -> Num(temperature)
    )

    val request = HttpRequest
      .newBuilder()
      .uri(URI.create(s"${config.baseUrl}/chat/completions"))
      .timeout(Duration.ofSeconds(config.timeoutSeconds))
      .header("Content-Type", "application/json")
      .header("Authorization", s"Bearer ${config.apiKey}")
      .POST(HttpRequest.BodyPublishers.ofString(payload.render()))
      .build()

    Logger.debug("llm", s"sending llm request to: ${request.uri()}")
    val response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))

    if response.statusCode() != 200
    then throw new RuntimeException(s"OpenAI Client error: ${response.statusCode()} :: ${response.body()}")

    val responseJson = ujson.read(response.body())

    Logger.debug("llm", s"received llm answer: ${responseJson.render(2)}")

    ChatCompletionResponseParser.parseOpenAICompatible(
      body = response.body(),
      fallbackModel = config.model,
      provider = providerName
    )
