package runtime

import org.virtuslab.yaml.*
import shared.OS.HostOs
import shared.{OS, Resources}

/** Resolves bundled runtime provider implementations from internal OS-specific config resources. */
object ProviderSelector:

  def implementationFor(family: String, osName: String = System.getProperty("os.name", "unknown")): String =
    val hostOs = OS.detectHostOs(osName)
    val providers = loadProviderMap(hostOs)
    providers.getOrElse(
      family,
      throw RuntimeException(
        s"No bundled default provider implementation is defined for builtin family '$family' on host OS '${hostOs.name}'"
      )
    )

  private def loadProviderMap(hostOs: HostOs): Map[String, String] =
    val resourcePath = inferResourcesPathFor(hostOs)
      .getOrElse { throw RuntimeException(s"No bundled provider available for host OS '${hostOs.name}'") }

    val providerResourceContent = Resources.load(resourcePath)
      .getOrElse { throw RuntimeException(s"Missing bundled provider definition resource: $resourcePath") }
      .as[ProviderDefinition]

    providerResourceContent match
      case Right(config) => config.providers
      case Left(error) =>
        throw RuntimeException(s"Failed to parse bundled provider definition resource '$resourcePath': $error")

  private def inferResourcesPathFor(hostOs: HostOs): Option[String] = hostOs match
    case HostOs.Linux    => Some("stdlib/platform/platform-defaults/linux.yaml")
    case HostOs.MacOs    => Some("stdlib/platform/platform-defaults/macos.yaml")
    case HostOs.Windows  => None
    case HostOs.Other(_) => None

  private case class ProviderDefinition(providers: Map[String, String]) derives YamlDecoder
