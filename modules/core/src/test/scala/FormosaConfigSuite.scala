import config.FormosaConfig

import java.nio.file.Files

class FormosaConfigSuite extends munit.FunSuite:

  test("loads config without target provider selections"):
    val formosaDir = Files.createTempDirectory("formosa-config-")
    Files.writeString(
      formosaDir.resolve("config.yaml"),
      """|open-ai-client:
         |  base-url: "http://localhost:11434/v1"
         |  model: "codellama:34b"
         |  timeout-seconds: 30
         |
         |debug:
         |  build-artifacts: true
         |
         |logging:
         |  level: DEBUG
         |""".stripMargin
    )

    val settings = FormosaConfig.load(formosaDir)

    assertEquals(settings.timeoutSeconds, 30)
    assertEquals(settings.buildArtifacts, true)
    assertEquals(settings.logLevel, logging.Logger.Level.Debug)

  test("loading without a config file uses defaults and writes nothing"):
    val formosaDir = Files.createTempDirectory("formosa-config-").resolve(".formosa")
    assertEquals(FormosaConfig.load(formosaDir).backendLanguage, "go")
    assert(Files.notExists(formosaDir))

  test("creating the default config keeps an existing file"):
    val formosaDir = Files.createTempDirectory("formosa-config-").resolve(".formosa")
    val file = formosaDir.resolve("config.yaml")
    FormosaConfig.createDefault(formosaDir)
    assertEquals(FormosaConfig.load(formosaDir).timeoutSeconds, 3000)
    Files.writeString(file, "edited")
    FormosaConfig.createDefault(formosaDir)
    assertEquals(Files.readString(file), "edited")
