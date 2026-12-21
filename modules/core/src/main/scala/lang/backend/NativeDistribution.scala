package lang.backend

import java.nio.file.{Files, Path}
import scala.jdk.OptionConverters.*

/** Release layout: bin/formosa and toolchains/<backend>. Source builds use system tools. */
object NativeDistribution:
  def toolchain(id: BackendId): Option[Path] =
    if !sys.props.get("org.graalvm.nativeimage.imagecode").contains("runtime") then None
    else
      ProcessHandle.current().info().command().toScala
        .map(command => Path.of(command).toRealPath().getParent)
        .filter(_.endsWith("bin"))
        .map(_.resolveSibling("toolchains"))
        .filter(Files.isDirectory(_))
        .map(_.resolve(id.value))
