package verification.smt

import lang.{DiagnosticDomain, Result}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.{CompletableFuture, TimeUnit, TimeoutException}
import scala.util.control.NonFatal

/** One isolated solver process per obligation. None means the wall-clock deadline expired. */
trait Z3Toolchain:
  def run(script: String, modelRequest: Option[String], timeoutSeconds: Int): Result[Option[String]]

object Z3Toolchain:
  def system: Z3Toolchain = external(sys.env.get("FORMOSA_Z3_PATH").filter(_.nonEmpty).getOrElse("z3"))

  def external(executable: String): Z3Toolchain = new Z3Toolchain:
    def run(script: String, modelRequest: Option[String], timeoutSeconds: Int): Result[Option[String]] =
      try
        val process = new ProcessBuilder(executable, "-in", "-smt2").redirectErrorStream(true).start()
        communicate(process, script, modelRequest, timeoutSeconds)
      catch
        case NonFatal(error) =>
          Result.failure(
            DiagnosticDomain.verification,
            s"Could not run Z3 '$executable'. Check FORMOSA_Z3_PATH or PATH. ${error.getMessage}"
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
