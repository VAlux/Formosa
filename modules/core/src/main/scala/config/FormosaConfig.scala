package config

import http.*
import logging.Logger
import org.virtuslab.yaml.*

import java.nio.file.{Files, Path}
import scala.util.matching.Regex

/** Reads the active completion client, debug options, and logging from `.formosa/config.yaml`.
  *
  * String values support `${VAR}` and `${VAR:-default}` placeholders resolved against environment variables at load
  * time. A placeholder with no default and no matching env var resolves to `null`.
  *
  * `azure-open-ai-client` takes precedence over `open-ai-client` when both sections are present. Without a file
  * the defaults apply. Only [[createDefault]] writes one.
  */
object FormosaConfig:

  private val placeholder: Regex = """\$\{([^}:-]+)(?::-([^}]*))?}""".r

  private val defaultConfigYaml =
    """|# By default goes to local ollama
       |open-ai-client:
       |  base-url: "${OPENAI_BASE_URL:-http://localhost:11434/v1}"
       |  api-key: "${OPENAI_API_KEY}"
       |  model: "${OPENAI_MODEL:-codellama:34b}"
       |  timeout-seconds: 3000
       |
       |# azure-open-ai-client:
       |#   endpoint: "${AZURE_OPENAI_ENDPOINT}"
       |#   deployment-name: "${AZURE_OPENAI_DEPLOYMENT}"
       |#   api-version: "2024-02-01"
       |#   api-key: "${AZURE_OPENAI_API_KEY}"
       |#   timeout-seconds: 3000
       |
       |debug:
       |  build-artifacts: false
       |
       |backend:
       |  language: go
       |
       |logging:
       |  level: INFO
       |""".stripMargin

  def load(formosaDir: Path): Settings =
    val configPath = formosaDir.resolve("config.yaml")
    val text = if Files.exists(configPath) then Files.readString(configPath) else defaultConfigYaml
    text.as[FormosaConfigYaml] match
      case Right(yaml) => buildSettings(yaml)
      case Left(error) => throw RuntimeException(s"Failed to parse .formosa/config.yaml: $error")

  /** Writes a config file to edit, unless there is one already. */
  def createDefault(formosaDir: Path): Unit =
    val configPath = formosaDir.resolve("config.yaml")
    if !Files.exists(configPath) then
      Files.createDirectories(formosaDir)
      Files.writeString(configPath, defaultConfigYaml)
      Logger.info("config", s"Created default config: $configPath")

  private def buildSettings(yaml: FormosaConfigYaml): Settings =
    val buildArtifacts = yaml.debug.exists(_.`build-artifacts`)
    val logLevel = yaml.logging.flatMap(_.level).map(Logger.Level.parse).getOrElse(Logger.Level.Info)
    val backendLanguage = yaml.backend.map(_.language).getOrElse("go")

    val base = yaml.`azure-open-ai-client` match
      case Some(az) => settingsFromAzure(az)
      case None =>
        yaml.`open-ai-client` match
          case Some(oa) => settingsFromOpenAI(oa)
          case None =>
            throw RuntimeException(
              "config.yaml must contain either 'open-ai-client' or 'azure-open-ai-client'"
            )
            
    base.copy(buildArtifacts = buildArtifacts, logLevel = logLevel, backendLanguage = backendLanguage)

  private def settingsFromOpenAI(s: OpenAiClientSection): Settings =
    val config = OpenAIClientConfig(
      baseUrl = resolveEnv(s.`base-url`),
      apiKey = s.`api-key`.map(resolveEnv).orNull,
      model = resolveEnv(s.model),
      timeoutSeconds = s.`timeout-seconds`
    )

    Settings(
      OpenAIApiClient(config),
      config.timeoutSeconds,
      buildArtifacts = false,
      logLevel = Logger.Level.Info,
      backendLanguage = "go"
    )

  /** Resolves `${VAR}` and `${VAR:-default}` expressions against [[sys.env]].
    *
    * When the whole value is a single placeholder whose variable is unset and has no default, returns `null` so
    * optional fields (e.g. `api-key`) remain absent rather than becoming an empty string.
    */
  private def resolveEnv(value: String): String =
    placeholder.findFirstMatchIn(value) match
      case Some(m) if m.matched == value =>
        sys.env.getOrElse(m.group(1), Option(m.group(2)).orNull)
      case _ =>
        placeholder.replaceAllIn(value, m => sys.env.getOrElse(m.group(1), Option(m.group(2)).getOrElse("")))

  private def settingsFromAzure(s: AzureOpenAiClientSection): Settings =
    val config = AzureOpenAIClientConfig(
      endpoint = resolveEnv(s.endpoint),
      deploymentName = resolveEnv(s.`deployment-name`),
      apiVersion = resolveEnv(s.`api-version`),
      apiKey = s.`api-key`.map(resolveEnv).orNull,
      timeoutSeconds = s.`timeout-seconds`
    )

    Settings(
      AzureOpenAIApiClient(config),
      config.timeoutSeconds,
      buildArtifacts = false,
      logLevel = Logger.Level.Info,
      backendLanguage = "go"
    )

  /** Runtime settings derived from `.formosa/config.yaml`.
    */
  final case class Settings(
      client: CompletionClient,
      timeoutSeconds: Int,
      buildArtifacts: Boolean,
      logLevel: Logger.Level,
      backendLanguage: String
  )

  private case class OpenAiClientSection(
      `base-url`: String,
      `api-key`: Option[String],
      model: String,
      `timeout-seconds`: Int
  ) derives YamlDecoder

  private case class AzureOpenAiClientSection(
      endpoint: String,
      `deployment-name`: String,
      `api-version`: String,
      `api-key`: Option[String],
      `timeout-seconds`: Int
  ) derives YamlDecoder

  private case class DebugSection(
      `build-artifacts`: Boolean
  ) derives YamlDecoder

  private case class LoggingSection(
      level: Option[String]
  ) derives YamlDecoder

  private case class BackendSection(
      language: String
  ) derives YamlDecoder

  private case class FormosaConfigYaml(
      `open-ai-client`: Option[OpenAiClientSection],
      `azure-open-ai-client`: Option[AzureOpenAiClientSection],
      debug: Option[DebugSection],
      backend: Option[BackendSection],
      logging: Option[LoggingSection]
  ) derives YamlDecoder
