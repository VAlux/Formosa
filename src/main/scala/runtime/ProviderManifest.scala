package runtime

import org.virtuslab.yaml.*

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

/** Runtime provider manifest loaded from `runtime/providers/<family>/<implementation>/provider.yaml`.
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
  /** Loads and validates a provider manifest for the requested family and implementation. */
  def load(root: Path, family: String, implementation: String): ProviderManifest =
    val providerDir = root.resolve(family).resolve(implementation)
    val manifestPath = providerDir.resolve("provider.yaml")
    if !Files.exists(manifestPath) then
      throw RuntimeException(s"Missing provider manifest: $manifestPath")
    Files.readString(manifestPath).as[ProviderManifest] match
      case Right(manifest) =>
        if manifest.family != family then
          throw RuntimeException(
            s"Provider manifest '$manifestPath' declares family '${manifest.family}', expected '$family'"
          )
        if manifest.implementation != implementation then
          throw RuntimeException(
            s"Provider manifest '$manifestPath' declares implementation '${manifest.implementation}', expected '$implementation'"
          )
        manifest
      case Left(error) =>
        throw RuntimeException(s"Failed to parse provider manifest '$manifestPath': $error")
