package http

import logging.Logger
import ujson.{Arr, Num, Obj, Str}

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets
import java.time.Duration

/** Configuration for Azure OpenAI Service.
  *
  * @param endpoint
  *   Azure resource endpoint, e.g. `https://my-resource.openai.azure.com`
  * @param deploymentName
  *   Name of the deployed model, used in the URL path instead of a `model` body field
  * @param apiVersion
  *   Azure OpenAI REST API version, e.g. `2024-02-01`
  * @param apiKey
  *   Azure API key (sent as `Api-Key` header)
  * @param timeoutSeconds
  *   HTTP connect and request timeout
  */
final case class AzureOpenAIClientConfig(
    endpoint: String,
    deploymentName: String,
    apiVersion: String,
    apiKey: String,
    timeoutSeconds: Int
)

/** [[CompletionClient]] backed by Azure OpenAI Service.
  */
final class AzureOpenAIApiClient(config: AzureOpenAIClientConfig) extends CompletionClient:
  private val http = HttpClient
    .newBuilder()
    .connectTimeout(Duration.ofSeconds(config.timeoutSeconds))
    .build()

  private val completionsUrl =
    s"${config.endpoint}/openai/deployments/${config.deploymentName}/chat/completions?api-version=${config.apiVersion}"

  def complete(messages: Seq[ChatMessage], temperature: Double = 2.0): String =
    val payload = Obj(
      "messages"    -> Arr.from(messages.map(_.asJson())),
      "temperature" -> Num(temperature)
    )

    val request = HttpRequest
      .newBuilder()
      .uri(URI.create(completionsUrl))
      .timeout(Duration.ofSeconds(config.timeoutSeconds))
      .header("Content-Type", "application/json")
      .header("Api-Key", config.apiKey)
      .POST(HttpRequest.BodyPublishers.ofString(payload.render()))
      .build()

    val response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))

    if response.statusCode() != 200
    then throw new RuntimeException(s"Azure OpenAI Client error: ${response.statusCode()} :: ${response.body()}")

    val responseJson = ujson.read(response.body())

    Logger.debug("llm", s"received llm answer: ${responseJson.render(2)}")

    responseJson("choices")(0)("message")("content").str
