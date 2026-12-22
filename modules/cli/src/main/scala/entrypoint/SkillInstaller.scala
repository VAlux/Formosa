package entrypoint

import lang.{DiagnosticDomain, Result}

import java.io.IOException
import java.nio.file.{Files, LinkOption, Path, StandardCopyOption}
import scala.util.Using

private[entrypoint] object SkillInstaller:
  // Keep the same layout in a checkout, the assembly JAR and the native image.
  private val resources = List(
    "agents/openai.yaml",
    "references/language.md",
    "references/stdlib.md",
    "references/web.md",
    "references/verification.md",
    "SKILL.md"
  )

  def install(directory: Path, force: Boolean): Result[Unit] =
    val root = directory.toAbsolutePath.normalize().resolve("formosa")
    try
      // Check every target before changing anything, including on an upgrade.
      val changes = resources.flatMap { name =>
        val target = root.resolve(name)
        for dir <- List(root, target.getParent) do
          if Files.exists(dir, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) then
            throw IOException(s"Expected a directory, refusing to install through $dir")
        val stream = Option(getClass.getResourceAsStream(s"/formosa/$name"))
          .getOrElse(throw IOException(s"Missing bundled skill resource: $name"))
        val content = Using.resource(stream)(_.readAllBytes())
        if Files.notExists(target, LinkOption.NOFOLLOW_LINKS) then Some(target -> content)
        else if !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) then
          throw IOException(s"Refusing to replace $target. Expected a regular file.")
        else if java.util.Arrays.equals(Files.readAllBytes(target), content) then None
        else if force then Some(target -> content)
        else throw IOException(s"$target has different contents. Review your edits before using --force.")
      }
      changes.foreach { (target, content) =>
        Files.createDirectories(target.getParent)
        val temp = Files.createTempFile(target.getParent, ".formosa-", ".tmp")
        try
          Files.write(temp, content)
          if force then Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
          else Files.move(temp, target)
        finally Files.deleteIfExists(temp)
      }
      println(s"Formosa skill installed at $root")
      Right(())
    catch
      case error: IOException => Result.failure(DiagnosticDomain.internal, s"Cannot install skill: ${error.getMessage}")
