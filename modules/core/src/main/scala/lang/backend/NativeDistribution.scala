package lang.backend

import java.nio.file.{Files, Path}
import scala.jdk.OptionConverters.*

/** Resolve tools relative to the real native executable, including when invoked through the installer symlink.
  * Once a distribution is detected, a missing private tool is an installation error.
  */
object NativeDistribution:
  def toolchain(id: BackendId): Option[Path] = root.map(_.resolve(id.value))

  def executable(name: String): Option[Path] = root.map(_.resolve(name).resolve("bin").resolve(name))

  private def root: Option[Path] =
    if !sys.props.get("org.graalvm.nativeimage.imagecode").contains("runtime") then None
    else
      ProcessHandle.current().info().command().toScala
        .map(command => Path.of(command).toRealPath().getParent)
        .filter(_.endsWith("bin"))
        .map(_.resolveSibling("toolchains"))
        .filter(Files.isDirectory(_))
