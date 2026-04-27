package runtime

import org.virtuslab.yaml.*
import shared.Resources

import java.nio.file.{Files, Path}

/** Mapping from a Formosa builtin name to the C symbol exported by a runtime provider.
  *
  * The symbol is recorded in provider manifests so the linker can validate that a selected provider satisfies the
  * builtin family expected by the program.
  */
final case class ProviderBuiltinBinding(
    name: String,
    symbol: String
) derives YamlDecoder

/** Runtime provider manifest loaded from packaged `stdlib/platform/providers/<family>/<implementation>/provider.yaml`.
  *
  * A manifest declares which C source files must be linked and which Formosa builtins the provider implementation
  * exports for a target family such as `time`, `random`, or `terminal`.
  */
final case class ProviderManifest(
    family: String,
    implementation: String,
    sources: List[String],
    builtins: List[ProviderBuiltinBinding]
) derives YamlDecoder:
  /** Resolves manifest source entries relative to the concrete provider directory. */
  def sourcePaths(providerDir: Path): List[Path] = sources.map(providerDir.resolve)

object ProviderManifest:
  private val providerRoot = "stdlib/platform/providers"

  /** Loads and validates a provider manifest for the requested family and implementation from packaged resources. */
  def load(family: String, implementation: String): ProviderManifest =
    val manifestResource = providerManifestResource(family, implementation)
    Resources
      .load(manifestResource)
      .getOrElse {
        throw RuntimeException(s"Missing provider manifest resource: $manifestResource")
      }
      .as[ProviderManifest] match
      case Right(manifest) =>
        if manifest.family != family then
          throw RuntimeException(
            s"Provider manifest resource '$manifestResource' declares family '${manifest.family}', expected '$family'"
          )
        if manifest.implementation != implementation then
          throw RuntimeException(
            s"Provider manifest resource '$manifestResource' declares implementation '${manifest.implementation}', expected '$implementation'"
          )
        manifest
      case Left(error) =>
        throw RuntimeException(s"Failed to parse provider manifest resource '$manifestResource': $error")

  /** Extracts the provider's source files into the build directory so clang can compile them by filesystem path. */
  def materializeSources(family: String, implementation: String, buildDir: Path): (ProviderManifest, List[Path]) =
    val manifest = load(family, implementation)
    val providerDir = buildDir.resolve("providers").resolve(family).resolve(implementation)
    Files.createDirectories(providerDir)

    val sourcePaths = manifest.sources.map { source =>
      val resourcePath = providerSourceResource(family, implementation, source)
      val content = Resources.load(resourcePath).getOrElse {
        throw RuntimeException(s"Missing provider source resource: $resourcePath")
      }
      val target = providerDir.resolve(source)
      Option(target.getParent).foreach(Files.createDirectories(_))
      Files.writeString(target, content)
      target
    }

    (manifest, sourcePaths)

  private def providerManifestResource(family: String, implementation: String): String =
    s"$providerRoot/$family/$implementation/provider.yaml"

  private def providerSourceResource(family: String, implementation: String, source: String): String =
    s"$providerRoot/$family/$implementation/$source"
