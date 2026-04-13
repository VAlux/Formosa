package lang.compiler

import java.io.IOException
import java.nio.file.Files
import scala.sys.process.*
import scala.util.Try

/** Invokes the system clang to compile and run a test harness for one block. */
object ClangCompiler:

  /** Writes `blockSource` and `harness` to temp files, compiles them together with clang, runs the resulting binary,
    * then cleans up. Both files are compiled as a single translation unit so the harness can forward-declare and call
    * the block function.
    *
    * @return
    *   [[CompileResult]] with captured stdout/stderr regardless of success or failure
    */
  def compileAndRun(blockSource: String, harness: String, clangPath: String = "clang"): CompileResult =
    compileAndRun(List("block.c" -> blockSource, "harness.c" -> harness), clangPath)

  /** Writes multiple translation units, compiles them together, and runs the resulting binary. */
  def compileAndRun(sources: List[(String, String)], clangPath: String): CompileResult =
    val tmpDir = Files.createTempDirectory("formosa_c_")
    val sourceFiles = sources.map { case (filename, source) => tmpDir.resolve(filename) -> source }
    val binFile = tmpDir.resolve("harness_bin")

    try
      sourceFiles.foreach { case (path, source) => Files.writeString(path, source) }

      val stdout = new StringBuilder
      val stderr = new StringBuilder
      val logger = ProcessLogger(out => stdout.append(out).append("\n"), err => stderr.append(err).append("\n"))

      val compileExit =
        try
          Process(Seq(clangPath, "-std=c23") ++ sourceFiles.map(_._1.toString) ++ Seq("-o", binFile.toString)).!(logger)
        catch
          case _: IOException =>
            return CompileResult(
              127,
              "",
              s"clang not found at '$clangPath'. Install Clang or set clang-path in .formosa/config.yaml"
            )

      if compileExit != 0 then CompileResult(compileExit, stdout.toString.trim, stderr.toString.trim)
      else
        val runExit = Process(binFile.toString).!(logger)
        CompileResult(runExit, stdout.toString.trim, stderr.toString.trim)
    finally
      (sourceFiles.map(_._1) :+ binFile).foreach(p => Try(Files.deleteIfExists(p)))
      Try(Files.deleteIfExists(tmpDir))

  final case class CompileResult(exitCode: Int, stdout: String, stderr: String):
    def success: Boolean = exitCode == 0
