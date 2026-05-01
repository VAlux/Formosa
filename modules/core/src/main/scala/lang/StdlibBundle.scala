package lang

import shared.Resources

import java.nio.file.Paths
import scala.jdk.CollectionConverters.*

object StdlibBundle:
  private val stdlibRoot = "stdlib"

  def resolveImport(currentStdPath: String, rawImport: String): String =
    if isStdImport(rawImport) then normalizeStdImport(rawImport)
    else
      val base = Option(Paths.get(currentStdPath).getParent).getOrElse(Paths.get(""))
      normalizeStdRelativePath(base.resolve(rawImport).normalize().toString)

  def isStdImport(path: String): Boolean =
    path.trim.startsWith("std/")

  def normalizeStdImport(path: String): String =
    val withoutPrefix = path.trim.stripPrefix("std/")
    normalizeStdRelativePath(withoutPrefix)

  private def normalizeStdRelativePath(raw: String): String =
    val normalized = raw.replace('\\', '/')

    val path = Paths.get(normalized).normalize()
    if path.isAbsolute then throw RuntimeException(s"Stdlib import must be relative, got '$raw'")

    val rendered = path.iterator().asScala.map(_.toString).mkString("/")
    if rendered.isEmpty || rendered == "." || rendered.startsWith("..")
    then throw RuntimeException(s"Stdlib import escapes the stdlib root: '$raw'")

    rendered

  def loadSource(stdPath: String): String =
    val normalized = normalizeStdRelativePath(stdPath)
    Resources
      .load(s"$stdlibRoot/$normalized")
      .getOrElse(throw RuntimeException(s"Missing bundled stdlib module: std/$normalized"))
