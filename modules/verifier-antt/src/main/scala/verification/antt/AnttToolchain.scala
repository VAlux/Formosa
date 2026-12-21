package verification.antt

import lang.{DiagnosticDomain, Result}
import lang.verification.VerificationResult
import lang.verification.VerificationResult.{Proven, Unknown}

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.security.MessageDigest
import java.util.concurrent.{TimeUnit, TimeoutException}
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.control.NonFatal

private[antt] trait AnttToolchain:
  def check(declaration: String, timeoutSeconds: Int): Result[VerificationResult]

private[antt] object AnttToolchain:
  private val modules =
    List("Types", "Int32", "Int64", "Expressions", "Evaluation", "Contracts", "Flow", "Arrays", "Loops")
  private val theorem = "Formosa.Proof.goal"

  private[antt] def accepted(output: String): Boolean =
    val lines = output.trim.linesIterator.toList
    val prefix = s"""-- content hash of the statement of "$theorem": """
    val named = lines.exists { line =>
      line.startsWith(prefix) && line.drop(prefix.length).matches("[0-9a-f]{64}; 0 level parameters")
    }
    named &&
      lines.exists(_.endsWith("items that took an answer from native code: 0; axioms: none")) &&
      lines.lastOption.contains("passed")

  private def rejection(output: String): String =
    val details = output.linesIterator.filterNot { line =>
      line.contains("declaration(s) admitted") || line.contains(": warning:")
    }.mkString("\n").trim
    (if details.isEmpty then output.trim else details).take(1500)

  private def resource(name: String): String =
    val stream = Option(getClass.getResourceAsStream(s"/antt/$name"))
      .getOrElse(throw IllegalStateException(s"Missing AnTT resource '$name'"))
    Using.resource(stream)(s => new String(s.readAllBytes(), UTF_8))

  private def fingerprint(file: Path): String =
    require(Files.isRegularFile(file) && Files.isExecutable(file), s"Missing executable '$file'")
    val hash = MessageDigest.getInstance("SHA-256")
    Using.resource(Files.newInputStream(file)) { in =>
      val bytes = new Array[Byte](65536)
      Iterator.continually(in.read(bytes)).takeWhile(_ >= 0).foreach(n => hash.update(bytes, 0, n))
    }
    java.util.HexFormat.of().formatHex(hash.digest())

  def load(home: Option[Path]): Result[AnttToolchain] =
    val hint = "Run scripts/prepare-antt.sh and set FORMOSA_ANTT_HOME to its absolute installation directory."
    try
      val root = home.filter(_.isAbsolute).getOrElse(throw IllegalArgumentException("Missing FORMOSA_ANTT_HOME"))
      val revision = resource("revision.txt").trim
      val tools = List("bin/antt", "bin/antt-core")
      val expected = revision :: tools.map(t => s"${fingerprint(root.resolve(t))}  $t")
      if Files.readAllLines(root.resolve("manifest")).asScala.toList != expected then
        Result.failure(DiagnosticDomain.verification, s"AnTT revision or binary mismatch. Expected $revision. $hint")
      else Right(new External(root))
    catch case NonFatal(e) =>
      Result.failure(DiagnosticDomain.verification, s"Could not load experimental AnTT. ${e.getMessage}. $hint")

  private final class External(root: Path) extends AnttToolchain:
    def check(declaration: String, timeoutSeconds: Int): Result[VerificationResult] =
      try
        val dir = Files.createTempDirectory("formosa-antt-")
        try
          val src = Files.createDirectory(dir.resolve("src"))
          Files.writeString(dir.resolve("antt-project.json"), """{"name":"Formosa"}""")
          val names = modules :+ "Proof"
          Files.writeString(src.resolve("Lib.antt"), names.map(n => s"pub mod $n\n").mkString)
          modules.foreach { name =>
            Files.writeString(src.resolve(s"$name.antt"), resource(s"Formosa/$name.antt"))
          }
          Files.writeString(src.resolve("Proof.antt"), declaration)
          run(dir, timeoutSeconds)
        finally
          Using.resource(Files.walk(dir))(_.iterator().asScala.toList.reverse.foreach(Files.deleteIfExists))
      catch
        case _: TimeoutException => Right(Unknown(s"AnTT timed out after $timeoutSeconds seconds"))
        case NonFatal(e) => Result.failure(DiagnosticDomain.verification, s"Could not run AnTT. ${e.getMessage}")

    private def run(dir: Path, timeoutSeconds: Int): Result[VerificationResult] =
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds.toLong)
      val cache = Files.createDirectory(dir.resolve("cache"))
      def read(log: Path): String =
        Using.resource(Files.newInputStream(log))(s => new String(s.readNBytes(65536), UTF_8))

      def invoke(tool: String, args: List[String], out: Path): Result[Unit] =
        val log = dir.resolve("errors.log")
        val builder = new ProcessBuilder((root.resolve(s"bin/$tool").toString +: args)*)
          .directory(dir.toFile).redirectError(log.toFile).redirectOutput(out.toFile)
        val env = builder.environment()
        env.clear()
        env.put("HOME", dir.toString)
        env.put("TMPDIR", dir.toString)
        env.put("ANTT_CACHE_DIR", cache.toString)
        val process = builder.start()
        try
          process.getOutputStream.close()
          if !process.waitFor(deadline - System.nanoTime(), TimeUnit.NANOSECONDS) then throw new TimeoutException()
          if process.exitValue() == 0 then Right(())
          else
            val message = rejection(read(log) + "\n" + read(out))
            Result.failure(DiagnosticDomain.verification, s"$tool refused the proof. $message")
        finally if process.isAlive then process.destroyForcibly().waitFor()

      // No /proc on macOS. Export each module separately in dependency order, without cached objects
      // or --standalone (which can redeclare the kernel's own Prim definitions).
      val names = modules :+ "Proof"
      val kernel = if sys.props("os.name") == "Linux" then "both" else "new"
      val args = List("--kernel", kernel, "--hashes", "--show", theorem) ++ names.map(_ + ".core.antt")
      val verdict = dir.resolve("verdict")
      for
        _ <- invoke("antt", List("check", "--no-cache", "src"), dir.resolve("check.log"))
        _ <- names.foldLeft[Result[Unit]](Right(())) { (result, name) =>
          val print = List("print", "--no-cache", s"src/$name.antt")
          result.flatMap(_ => invoke("antt", print, dir.resolve(s"$name.core.antt")))
        }
        _ <- invoke("antt-core", args, verdict)
        result <-
          if accepted(read(verdict)) then Right(Proven)
          else Result.failure(DiagnosticDomain.verification, "Incomplete AnTT kernel response")
      yield result
