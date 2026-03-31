package http

import ujson.{Arr, Num, Obj, Str}

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets
import java.time.Duration
import scala.io.Source

/** Configuration for Azure OpenAI Service.
  *
  * @param endpoint       Azure resource endpoint, e.g. `https://my-resource.openai.azure.com`
  * @param deploymentName Name of the deployed model, used in the URL path instead of a `model` body field
  * @param apiVersion     Azure OpenAI REST API version, e.g. `2024-02-01`
  * @param apiKey         Azure API key (sent as `Api-Key` header)
  * @param timeoutSeconds HTTP connect and request timeout
  */
final case class AzureOpenAIClientConfig(
    endpoint: String,
    deploymentName: String,
    apiVersion: String,
    apiKey: String,
    timeoutSeconds: Int
)

/** [[CompletionClient]] backed by Azure OpenAI Service.
  *
  * Differences from the standard OpenAI client:
  *   - URL: `{endpoint}/openai/deployments/{deploymentName}/chat/completions?api-version={apiVersion}`
  *   - Auth: `Api-Key` header instead of `Authorization: Bearer`
  *   - No `model` field in the request body (deployment is encoded in the URL)
  */
final class AzureOpenAIApiClient(config: AzureOpenAIClientConfig) extends CompletionClient:
  private val astSchema = ujson.read(Source.fromResource("grammar/AST.json").mkString)

  private val http = HttpClient
    .newBuilder()
    .connectTimeout(Duration.ofSeconds(config.timeoutSeconds))
    .build()

  private val completionsUrl =
    s"${config.endpoint}/openai/deployments/${config.deploymentName}/chat/completions?api-version=${config.apiVersion}"

  def complete(messages: Seq[ChatMessage], temperature: Double = 2.0): String =
    val payload = Obj(
      "messages" -> Arr.from(messages.map(_.asJson())),
      "temperature" -> Num(temperature),
      "response_format" -> Obj(
        "type" -> Str("json_schema"),
        "json_schema" -> Obj(
          "name"   -> Str("AST"),
          "schema" -> astSchema
        )
      )
    )

    println(s"calling completion with payload: ${payload.render(2)}")

    val request = HttpRequest
      .newBuilder()
      .uri(URI.create(completionsUrl))
      .timeout(Duration.ofSeconds(config.timeoutSeconds))
      .header("Content-Type", "application/json")
      .header("Api-Key", config.apiKey)
      .POST(HttpRequest.BodyPublishers.ofString(payload.render()))
      .build()

    println(s"Sending request to ${request.uri()}")

    val response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))

    if response.statusCode() != 200
    then throw new RuntimeException(s"Azure OpenAI Client error: ${response.statusCode()} :: ${response.body()}")

    val responseJson = ujson.read(response.body())

    println(s"received llm answer: ${responseJson.render(2)}")

    responseJson("choices")(0)("message")("content").str
