package tools

import java.io.InputStream
import java.nio.file.{Files, Path, Paths, StandardCopyOption}
import java.security.MessageDigest
import scala.util.Using

object BundledTools:

  final case class Platform(os: String, arch: String, exeSuffix: String):
    def folder: String = s"$os-$arch"

  def detectPlatform(): Platform =
    val os = sys.props.getOrElse("os.name", "").toLowerCase
    val arch = sys.props.getOrElse("os.arch", "").toLowerCase

    val normOs =
      if os.contains("win") then "windows"
      else if os.contains("mac") || os.contains("darwin") then "macos"
      else "linux"

    val normArch = arch match
      case a if a.contains("aarch") || a.contains("arm64")  => "aarch64"
      case a if a.contains("x86_64") || a.contains("amd64") => "amd64"
      case other                                            => throw new RuntimeException(s"Unsupported arch: $other")

    val exeSuffix = if normOs == "windows" then ".exe" else ""
    Platform(normOs, normArch, exeSuffix)

  /** Optional: known SHA-256 of embedded files (fill these with your real hashes).
    */
  private val sha256: Map[String, String] = Map(
    // e.g. "macos-aarch64/wat2wasm" -> "ab12cd34..."
  )

  private def sha256Hex(bytes: Array[Byte]): String =
    val md = MessageDigest.getInstance("SHA-256")
    md.update(bytes)
    md.digest.map("%02x".format(_)).mkString

  private def extractBundledTools(resourcePath: String) =
    val inputStream: InputStream =
      Option(getClass.getResourceAsStream(s"/$resourcePath"))
        .getOrElse(throw new IllegalArgumentException(s"Missing resource: /$resourcePath"))

    val cacheBase =
      sys.env
        .get("XDG_CACHE_HOME")
        .map(Paths.get(_))
        .orElse(sys.env.get("LOCALAPPDATA").map(Paths.get(_)))
        .getOrElse(Paths.get(System.getProperty("java.io.tmpdir")))

    val targetDir = cacheBase
      .resolve("formosa-wabt")
      .resolve(resourcePath.split('/').init.mkString("/"))

    Files.createDirectories(targetDir)

    val fileName = resourcePath.split('/').last
    val target = targetDir.resolve(fileName)

    Using.resource(inputStream) { in =>
      Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING)
    }

    // Verify checksum if we know it
    sha256.get(resourcePath).foreach { expected =>
      val got = sha256Hex(Files.readAllBytes(target))
      if !got.equalsIgnoreCase(expected)
      then throw new SecurityException(s"Checksum mismatch for $resourcePath (expected $expected, got $got)")
    }

    // Make executable on non-Windows
    if !System.getProperty("os.name").toLowerCase.contains("win")
    then target.toFile.setExecutable(true, /*ownerOnly*/ true)

    target

  /** Extracts a resource to cache dir (or temp), marks exec on *nix, verifies hash if provided.
    */
  def materializeTool(resourcePath: String, toolName: String): Path =
    sys.env
      .get("FORMOSA_WABT_DIR") // Can be set to override default search
      .map(dir => Paths.get(dir).resolve(toolName))
      .filter(path => Files.isExecutable(path))
      .getOrElse { extractBundledTools(resourcePath) }
