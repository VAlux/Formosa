package lang.compiler

import java.io.IOException
import java.nio.file.Files
import scala.sys.process.*
import scala.util.Try

/** Invokes the system clang to compile and run a test harness for one block. */
object ClangCompiler:

  final case class CompileResult(exitCode: Int, stdout: String, stderr: String):
    def success: Boolean = exitCode == 0

  /** Writes `blockSource` and `harness` to temp files, compiles them together with clang, runs the resulting binary,
    * then cleans up. Both files are compiled as a single translation unit so the harness can forward-declare and call
    * the block function.
    *
    * @return
    *   [[CompileResult]] with captured stdout/stderr regardless of success or failure
    */
  def compileAndRun(blockSource: String, harness: String, clangPath: String = "clang"): CompileResult =
    val tmpDir = Files.createTempDirectory("formosa_c_")
    val srcFile = tmpDir.resolve("block.c")
    val harnessFile = tmpDir.resolve("harness.c")
    val binFile = tmpDir.resolve("harness_bin")

    try
      Files.writeString(srcFile, blockSource)
      Files.writeString(harnessFile, harness)

      val stdout = new StringBuilder
      val stderr = new StringBuilder
      val logger = ProcessLogger(out => stdout.append(out).append("\n"), err => stderr.append(err).append("\n"))

      val compileExit =
        try
          Process(Seq(clangPath, "-std=c23", srcFile.toString, harnessFile.toString, "-o", binFile.toString)).!(logger)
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
      Seq(srcFile, harnessFile, binFile).foreach(p => Try(Files.deleteIfExists(p)))
      Try(Files.deleteIfExists(tmpDir))
