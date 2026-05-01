package lang.compiler

import shared.CompositeProcessLogger

import java.io.IOException
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.sys.process.*
import scala.util.Try

/** Invokes the system Go toolchain to build and run generated Formosa programs. */
object GoToolchain:
  val DefaultGoPath = "go"
  val DefaultGofmtPath = "gofmt"
  val GoDirective = "1.26"

  def compileAndRun(blockSource: String, harness: String, goPath: String = DefaultGoPath): CompileResult =
    compileAndRun(List("block.go" -> blockSource, "harness.go" -> harness), goPath)

  def compileAndRun(sources: List[(String, String)], goPath: String): CompileResult =
    val tmpDir = Files.createTempDirectory("formosa_go_")
    val binFile = tmpDir.resolve("harness_bin")
    try
      writeModule(tmpDir)
      sources.foreach { case (filename, source) =>
        val path = tmpDir.resolve(filename)
        Option(path.getParent).foreach(Files.createDirectories(_))
        Files.writeString(path, source)
      }
      build(tmpDir, binFile, goPath) match
        case result if !result.success => result
        case _ =>
          val CompositeProcessLogger(stdout, stderr, logger) = CompositeProcessLogger()
          val runExit = Process(binFile.toString).!(logger)
          CompileResult(runExit, stdout.toString.trim, stderr.toString.trim)
    finally deleteRecursively(tmpDir)

  def build(buildDir: Path, outputBinary: Path, goPath: String = DefaultGoPath): CompileResult =
    val absoluteBuildDir = buildDir.toAbsolutePath.normalize()
    val absoluteOutputBinary = outputBinary.toAbsolutePath.normalize()
    writeModule(absoluteBuildDir)
    val CompositeProcessLogger(stdout, stderr, logger) = CompositeProcessLogger()
    val exitCode =
      try Process(Seq(goPath, "build", "-o", absoluteOutputBinary.toString, "."), absoluteBuildDir.toFile).!(logger)
      catch
        case _: IOException =>
          return CompileResult(
            127,
            "",
            s"go not found at '$goPath'. Install Go or make sure it is available on PATH."
          )
    CompileResult(exitCode, stdout.toString.trim, stderr.toString.trim)

  def gofmt(source: String, gofmtPath: String = DefaultGofmtPath): CompileResult =
    val tmpDir = Files.createTempDirectory("formosa_gofmt_")
    val sourceFile = tmpDir.resolve("source.go")
    try
      Files.writeString(sourceFile, source)
      val CompositeProcessLogger(stdout, stderr, logger) = CompositeProcessLogger()
      val exitCode =
        try Process(Seq(gofmtPath, sourceFile.toString)).!(logger)
        catch
          case _: IOException =>
            return CompileResult(
              127,
              "",
              s"gofmt not found at '$gofmtPath'. Install Go or make sure gofmt is available on PATH."
            )
      CompileResult(exitCode, stdout.toString.trim, stderr.toString.trim)
    finally deleteRecursively(tmpDir)

  def writeModule(buildDir: Path): Unit =
    Files.createDirectories(buildDir)
    val goMod = buildDir.resolve("go.mod")
    if !Files.exists(goMod) then
      Files.writeString(
        goMod,
        s"""|module formosa_generated
            |
            |go $GoDirective
            |""".stripMargin
      )

  private def deleteRecursively(path: Path): Unit =
    if Files.exists(path) then
      Files
        .walk(path)
        .iterator()
        .asScala
        .toList
        .sortBy(_.getNameCount)
        .reverse
        .foreach(filePath => Try(Files.deleteIfExists(filePath)))

  final case class CompileResult(exitCode: Int, stdout: String, stderr: String):
    def success: Boolean = exitCode == 0
