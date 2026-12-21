package verification.smt

import lang.{DiagnosticDomain, Result}
import lang.backend.NativeDistribution
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.security.MessageDigest
import java.util.concurrent.{CompletableFuture, TimeUnit, TimeoutException}
import scala.util.control.NonFatal

/** One isolated solver process per obligation. None means the wall-clock deadline expired. */
trait Z3Toolchain:
  def identity: String = getClass.getName
  def run(script: String, modelRequest: Option[String], timeoutSeconds: Int): Result[Option[String]]

object Z3Toolchain:
  def system: Z3Toolchain =
    resolve(sys.env.get("FORMOSA_Z3_PATH"), NativeDistribution.executable("z3"))

  private[smt] def resolve(overridePath: Option[String], bundled: => Option[Path]): Z3Toolchain =
    overridePath.filter(_.nonEmpty) match
      case Some(path) => external(path)
      case None =>
        bundled match
          case Some(path) => tool(path.toString, packaged = true)
          case None       => external("z3")

  def external(executable: String): Z3Toolchain = tool(executable, packaged = false)

  private def tool(executable: String, packaged: Boolean): Z3Toolchain = new Z3Toolchain:
    override lazy val identity: String =
      val candidates =
        if Path.of(executable).getParent != null then List(Path.of(executable))
        else sys.env.getOrElse("PATH", "").split(java.io.File.pathSeparator).toList.map(Path.of(_, executable))
      candidates.find(p => Files.isRegularFile(p) && Files.isExecutable(p)) match
        case None => s"missing:$executable"
        case Some(path) =>
          val hash = MessageDigest.getInstance("SHA-256")
          scala.util.Using.resource(Files.newInputStream(path)) { stream =>
            val buffer = new Array[Byte](65536)
            Iterator.continually(stream.read(buffer)).takeWhile(_ >= 0).foreach(n => hash.update(buffer, 0, n))
          }
          // The install directory can change on each Formosa upgrade, even for the same solver.
          val origin = if packaged then "bundled-z3" else path.toRealPath().toString
          s"$origin:${java.util.HexFormat.of().formatHex(hash.digest())}"

    def run(script: String, modelRequest: Option[String], timeoutSeconds: Int): Result[Option[String]] =
      try
        val process = new ProcessBuilder(executable, "-in", "-smt2").redirectErrorStream(true).start()
        communicate(process, script, modelRequest, timeoutSeconds)
      catch
        case NonFatal(error) =>
          val hint =
            if packaged then "Reinstall Formosa or set FORMOSA_Z3_PATH."
            else "Check FORMOSA_Z3_PATH or PATH."
          Result.failure(
            DiagnosticDomain.verification,
            s"Could not run Z3 '$executable'. $hint ${error.getMessage}"
          )

  private def communicate(
      process: Process,
      script: String,
      modelRequest: Option[String],
      timeoutSeconds: Int
  ): Result[Option[String]] =
    try
      // Bound the entire exchange, including a blocked write or a partial model.
      val response = CompletableFuture.supplyAsync(() => exchange(process, script, modelRequest))
      val (exit, text) = response.get(timeoutSeconds.toLong, TimeUnit.SECONDS)
      if exit == 0 then Right(Some(text))
      else Result.failure(DiagnosticDomain.verification, s"Z3 exited with status $exit. ${text.take(500)}")
    catch case _: TimeoutException => Right(None)
    finally if process.isAlive then process.destroyForcibly()

  private def exchange(process: Process, script: String, modelRequest: Option[String]): (Int, String) =
    val input = process.outputWriter(UTF_8)
    val output = process.inputReader(UTF_8)
    try
      input.write(script + "\n")
      input.flush()
      val status = Option(output.readLine()).getOrElse("").trim
      if status == "sat" then modelRequest.foreach(request => input.write(request + "\n"))
      input.close()
      val text = (Iterator.single(status) ++ Iterator.continually(output.readLine()).takeWhile(_ != null))
        .mkString("\n")
        .trim
      (process.waitFor(), text)
    finally
      input.close()
      output.close()
