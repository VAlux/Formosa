package config

import http.OpenAIClientConfig
import org.virtuslab.yaml.*

import java.nio.file.{Files, Path}
import scala.util.matching.Regex

/** Reads [[OpenAIClientConfig]] from `.formosa/config.yaml`.
  *
  * String values support `${VAR}` and `${VAR:-default}` placeholders that are
  * resolved against environment variables at load time. If a placeholder has
  * no default and the variable is absent the field resolves to `null`.
  *
  * The file is created with defaults on the first run.
  */
object FormosaConfig:

  private val placeholder: Regex = """\$\{([^}:-]+)(?::-([^}]*))?}""".r

  private val defaultConfigYaml =
    """|open-ai-client:
       |  base-url: "${OPENAI_BASE_URL:-http://localhost:11434/v1}"
       |  api-key: "${OPENAI_API_KEY}"
       |  model: "${OPENAI_MODEL:-codellama:34b}"
       |  timeout-seconds: 3000
       |""".stripMargin

  private case class OpenAiClientSection(
    `base-url`: String,
    `api-key`: Option[String],
    model: String,
    `timeout-seconds`: Int
  ) derives YamlDecoder

  private case class FormosaConfigYaml(`open-ai-client`: OpenAiClientSection) derives YamlDecoder

  def load(formosaDir: Path): OpenAIClientConfig =
    val configPath = formosaDir.resolve("config.yaml")

    if !Files.exists(configPath) then
      Files.createDirectories(formosaDir)
      Files.writeString(configPath, defaultConfigYaml)
      println(s"Created default config: $configPath")

    Files.readString(configPath).as[FormosaConfigYaml] match
      case Right(FormosaConfigYaml(client)) =>
        OpenAIClientConfig(
          baseUrl        = resolveEnv(client.`base-url`),
          apiKey         = client.`api-key`.map(resolveEnv).orNull,
          model          = resolveEnv(client.model),
          timeoutSeconds = client.`timeout-seconds`
        )
      case Left(error) =>
        throw RuntimeException(s"Failed to parse .formosa/config.yaml: $error")

  /** Resolves `${VAR}` and `${VAR:-default}` expressions against [[sys.env]].
    *
    * When the whole value is a single placeholder whose variable is unset and
    * has no default, returns `null` so optional fields (e.g. `api-key`) remain
    * absent rather than becoming an empty string.
    */
  private def resolveEnv(value: String): String =
    placeholder.findFirstMatchIn(value) match
      case Some(m) if m.matched == value =>
        sys.env.getOrElse(m.group(1), Option(m.group(2)).orNull)
      case _ =>
        placeholder.replaceAllIn(value, m =>
          sys.env.getOrElse(m.group(1), Option(m.group(2)).getOrElse(""))
        )
