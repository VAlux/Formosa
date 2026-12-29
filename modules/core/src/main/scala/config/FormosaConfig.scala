package config

import logging.Logger
import org.virtuslab.yaml.*

import java.nio.file.{Files, Path}

object FormosaConfig:
  final case class Settings(logLevel: Logger.Level = Logger.Level.Info, backendLanguage: String = "go")

  def load(formosaDir: Path): Settings =
    val path = formosaDir.resolve("config.yaml")
    if Files.notExists(path) then Settings()
    else
      Files.readString(path).as[FormosaConfigYaml] match
        case Right(yaml) =>
          Settings(
            yaml.logging.flatMap(_.level).map(Logger.Level.parse).getOrElse(Logger.Level.Info),
            yaml.backend.map(_.language).getOrElse("go")
          )
        case Left(error) => throw RuntimeException(s"Failed to parse .formosa/config.yaml: $error")

  private case class LoggingSection(level: Option[String]) derives YamlDecoder
  private case class BackendSection(language: String) derives YamlDecoder
  private case class FormosaConfigYaml(
      backend: Option[BackendSection],
      logging: Option[LoggingSection]
  ) derives YamlDecoder
