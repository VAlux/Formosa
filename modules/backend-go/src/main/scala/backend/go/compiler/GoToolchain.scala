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

  private def unavailable(tool: String): CompileResult =
    CompileResult(127, "", s"Could not run '$tool'. Reinstall Formosa or check your Go installation.")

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
        case _: IOException => return unavailable(go)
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
          case _: IOException => return unavailable(gofmt)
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

  /** Build the release alone, then run its package examples in a private, offline host module. */
  def testPackage(staged: Path, consumer: Option[String] = None, goPath: String = DefaultGoPath): CompileResult =
    val root = Files.createTempDirectory("formosa_policy_")
    try
      writeModule(root)
      val target = Files.createDirectory(root.resolve("policy"))
      scala.util.Using.resource(Files.list(staged)) { files =>
        files.iterator.asScala.filter(p => p.getFileName.toString.endsWith(".go")).foreach { file =>
          Files.copy(file, target.resolve(file.getFileName))
        }
      }
      consumer.foreach(src => Files.writeString(root.resolve("consumer_test.go"), src))
      val (go, defaults) = tool(goPath, DefaultGoPath)
      val env = defaults ++ Seq(
        "GOTOOLCHAIN" -> "local", "GOENV" -> "off", "GOFLAGS" -> "", "GOWORK" -> "off",
        "CGO_ENABLED" -> "0", "GOPROXY" -> "off", "GOSUMDB" -> "off"
      )
      def run(args: String*): CompileResult =
        val CompositeProcessLogger(stdout, stderr, logger) = CompositeProcessLogger()
        try CompileResult(Process(go +: args, root.toFile, env*).!(logger), stdout.toString.trim, stderr.toString.trim)
        catch case _: IOException => unavailable(go)
      val build = run("build", "./policy")
      if build.success then run("test", "-json", "-count=1", "./...") else build
    finally deleteRecursively(root)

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
