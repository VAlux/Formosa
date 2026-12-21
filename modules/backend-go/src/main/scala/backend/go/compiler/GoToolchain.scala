package lang.compiler

import lang.backend.{GeneratedArtifact, NativeDistribution}
import shared.CompositeProcessLogger

import java.io.IOException
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.sys.process.*
import scala.util.Try

/** Invokes the private release toolchain, or the system Go installation for source builds. */
object GoToolchain:
  val DefaultGoPath = "go"
  val DefaultGofmtPath = "gofmt"
  val GoDirective = "1.26"

  private val bundledRoot = NativeDistribution.toolchain(GeneratedArtifact.GoBackendId)

  private def tool(path: String, default: String): (String, Seq[(String, String)]) =
    bundledRoot match
      case Some(root) if path == default =>
        val env = Seq(
          "GOROOT" -> root.toString,
          "GOTOOLCHAIN" -> "local",
          "GOENV" -> "off",
          "GOFLAGS" -> "",
          "GOWORK" -> "off",
          "CGO_ENABLED" -> "0"
        )
        (root.resolve("bin").resolve(default).toString, env)
      case _ => (path, Seq.empty)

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
          val runExit = Process(Seq(binFile.toString)).!(logger)
          CompileResult(runExit, stdout.toString.trim, stderr.toString.trim)
    finally deleteRecursively(tmpDir)

  def build(buildDir: Path, outputBinary: Path, goPath: String = DefaultGoPath): CompileResult =
    val absoluteBuildDir = buildDir.toAbsolutePath.normalize()
    val absoluteOutputBinary = outputBinary.toAbsolutePath.normalize()
    writeModule(absoluteBuildDir)
    val CompositeProcessLogger(stdout, stderr, logger) = CompositeProcessLogger()
    val (go, env) = tool(goPath, DefaultGoPath)
    val exitCode =
      try Process(Seq(go, "build", "-o", absoluteOutputBinary.toString, "."), absoluteBuildDir.toFile, env*).!(logger)
      catch
        case _: IOException =>
          return CompileResult(
            127,
            "",
            s"Could not run '$go'. Reinstall Formosa or check your Go installation."
          )
    CompileResult(exitCode, stdout.toString.trim, stderr.toString.trim)

  def gofmt(source: String, gofmtPath: String = DefaultGofmtPath): CompileResult =
    val tmpDir = Files.createTempDirectory("formosa_gofmt_")
    val sourceFile = tmpDir.resolve("source.go")
    try
      Files.writeString(sourceFile, source)
      val CompositeProcessLogger(stdout, stderr, logger) = CompositeProcessLogger()
      val (gofmt, env) = tool(gofmtPath, DefaultGofmtPath)
      val exitCode =
        try Process(Seq(gofmt, sourceFile.toString), None, env*).!(logger)
        catch
          case _: IOException =>
            return CompileResult(
              127,
              "",
              s"Could not run '$gofmt'. Reinstall Formosa or check your Go installation."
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
