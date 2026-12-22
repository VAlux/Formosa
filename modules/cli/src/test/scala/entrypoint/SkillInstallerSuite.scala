package entrypoint

import lang.parser.Parser
import testsupport.TestSupport.*

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using

class SkillInstallerSuite extends munit.FunSuite:
  private val source = Path.of("skills", "formosa")

  private def paths(root: Path): List[Path] =
    Using.resource(Files.walk(root))(_.iterator.asScala.toList)

  private def withDirectory(body: Path => Unit): Unit =
    val work = Files.createTempDirectory("formosa skill ")
    try body(work)
    finally paths(work).reverse.foreach(Files.deleteIfExists(_))

  private def install(directory: Path, flags: String*): (Main.ExitCode, String) =
    val output = ByteArrayOutputStream()
    val stream = PrintStream(output)
    val code = Console.withOut(stream) {
      Console.withErr(stream) {
        val args = Array("install-skill", directory.toString) ++ flags
        Main.run(args, () => fail("Skill installation must not load provider settings"))
      }
    }
    code -> output.toString("UTF-8")

  test("installs a complete portable skill under the chosen directory and can be repeated"):
    withDirectory { work =>
      val directory = work.resolve("agent/skills")
      val root = directory.resolve("formosa")
      val (exit, output) = install(directory)
      assertEquals(exit, Main.ExitCode.SUCCESS, output)
      assert(Files.isRegularFile(root.resolve("SKILL.md")))
      for file <- paths(source) if Files.isRegularFile(file) && !Files.isHidden(file) do
        val installed = root.resolve(source.relativize(file))
        assertEquals(Files.mismatch(file, installed), -1L, installed.toString)
      assertEquals(install(directory)._1, Main.ExitCode.SUCCESS)
    }

  test("detects conflicts before writing and upgrades only bundled files with --force"):
    withDirectory { work =>
      val root = Files.createDirectory(work.resolve("formosa"))
      val local = Files.writeString(root.resolve("SKILL.md"), "local edits")
      val extra = Files.writeString(root.resolve("notes.md"), "keep me")
      val (exit, output) = install(work)
      assertEquals(exit, Main.ExitCode.ERROR)
      assert(output.contains("--force"), output)
      assertEquals(Files.readString(local), "local edits")
      assert(!Files.exists(root.resolve("references")))
      assertEquals(install(work, "--force")._1, Main.ExitCode.SUCCESS)
      assertEquals(Files.mismatch(source.resolve("SKILL.md"), local), -1L)
      assertEquals(Files.readString(extra), "keep me")
    }

  test("does not install through a symlink inside the skill, even with --force"):
    withDirectory { work =>
      val other = Files.createDirectory(work.resolve("other"))
      val root = Files.createDirectory(work.resolve("formosa"))
      Files.createSymbolicLink(root.resolve("references"), other)
      assertEquals(install(work, "--force")._1, Main.ExitCode.ERROR)
      assertEquals(paths(other), List(other))
      assert(!Files.exists(root.resolve("SKILL.md")))
    }

  test("each standalone Formosa example in the installed skill parses with its imports"):
    withDirectory { work =>
      unwrap(SkillInstaller.install(work, force = false))
      val examples = "(?ms)^```fz\\R(.*?)^```".r
      val docs = paths(work.resolve("formosa")).filter(_.toString.endsWith(".md"))
      for doc <- docs do
        val snippets = examples.findAllMatchIn(Files.readString(doc)).map(_.group(1)).toList
        if doc.endsWith("SKILL.md") then assert(snippets.nonEmpty)
        for (snippet, index) <- snippets.zipWithIndex do
          val path = Files.writeString(work.resolve(s"${doc.getFileName}-$index.fz"), snippet)
          Parser.parseProgramDef(path).left.foreach(report => fail(render(report)))
    }
