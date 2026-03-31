package config

import http.OpenAIClientConfig
import org.yaml.snakeyaml.Yaml

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.matching.Regex

/** Reads [[OpenAIClientConfig]] from `.formosa/config.yaml`.
  *
  * String values support `${VAR}` and `${VAR:-default}` placeholders that are resolved against environment variables at
  * load time. If a placeholder has no default and the variable is absent the field resolves to `null`.
  *
  * The file is created with commented defaults on the first run.
  */
object FormosaConfig:

  private val placeholder: Regex = """\$\{([^}:-]+)(?::-(.[^}]*))?\}""".r

  private val defaultConfigYaml =
    """|open-ai-client:
       |  base-url: "${OPENAI_BASE_URL:-http://localhost:11434/v1}"
       |  api-key: "${OPENAI_API_KEY}"
       |  model: "${OPENAI_MODEL:-codellama:34b}"
       |  timeout-seconds: 3000
       |""".stripMargin

  def load(formosaDir: Path): OpenAIClientConfig =
    val configPath = formosaDir.resolve("config.yaml")

    if !Files.exists(configPath) then
      Files.createDirectories(formosaDir)
      Files.writeString(configPath, defaultConfigYaml)
      println(s"Created default config: $configPath")

    val root = Yaml().load[java.util.Map[String, Any]](Files.readString(configPath)).asScala
    val client = root("open-ai-client").asInstanceOf[java.util.Map[String, Any]].asScala

    def str(key: String): String =
      client.get(key).map(v => resolveEnv(v.toString)).orNull

    def int(key: String, default: Int): Int =
      client.get(key).map(_.toString.toInt).getOrElse(default)

    OpenAIClientConfig(
      baseUrl = str("base-url"),
      apiKey = str("api-key"),
      model = str("model"),
      timeoutSeconds = int("timeout-seconds", 3000)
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
