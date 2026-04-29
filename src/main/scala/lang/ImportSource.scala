package lang

import java.nio.file.{Files, Path}

private[lang] sealed trait ImportSource:
  def id: String
  def displayPath: String
  def readText(): String
  def readRelativeText(rawPath: String): String
  def resolveImport(rawImport: String): ImportSource

private[lang] object ImportSource:

  def fromFile(path: Path): ImportSource =
    FileImportSource(path.toAbsolutePath.normalize())

  def fromStdlib(stdPath: String): ImportSource =
    StdlibImportSource(StdlibBundle.normalizeStdImport(s"std/$stdPath"))

  private final case class FileImportSource(path: Path) extends ImportSource:
    override val id: String = s"file:${path.toString}"
    override val displayPath: String = path.toString
    override def readText(): String = Files.readString(path)
    override def readRelativeText(rawPath: String): String =
      val parent = Option(path.getParent).getOrElse(path.getFileSystem.getPath("."))
      val target = parent.resolve(rawPath).normalize()
      Files.readString(target)
    override def resolveImport(rawImport: String): ImportSource =
      if StdlibBundle.isStdImport(rawImport) then StdlibImportSource(StdlibBundle.normalizeStdImport(rawImport))
      else
        val parent = Option(path.getParent).getOrElse(path.getFileSystem.getPath("."))
        FileImportSource(parent.resolve(rawImport).normalize())

  private final case class StdlibImportSource(stdPath: String) extends ImportSource:
    override val id: String = s"std:$stdPath"
    override val displayPath: String = s"std/$stdPath"
    override def readText(): String = StdlibBundle.loadSource(stdPath)
    override def readRelativeText(rawPath: String): String =
      StdlibBundle.loadSource(StdlibBundle.resolveImport(stdPath, rawPath))
    override def resolveImport(rawImport: String): ImportSource =
      StdlibImportSource(StdlibBundle.resolveImport(stdPath, rawImport))
