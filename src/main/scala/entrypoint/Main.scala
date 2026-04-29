package entrypoint

import config.FormosaConfig
import entrypoint.CliContext.*
import lang.*
import lang.compiler.{Crystalliser, TestRunner}
import lang.parser.Parser
import logging.Logger

import java.nio.file.{Files, Path, Paths}
import scala.concurrent.ExecutionContext
import scala.sys.process.*
import scala.util.control.NonFatal

object Main:

  private[entrypoint] def validateProgramPath(path: Path): Either[String, Path] =
    val normalized = path.toAbsolutePath.normalize()
    if Files.isRegularFile(normalized) then Right(normalized)
    else Left(s"Program file not found: $normalized")

  enum ExitCode(val value: Int):
    case SUCCESS extends ExitCode(0)
    case ERROR extends ExitCode(1)

  def main(args: Array[String]): Unit =
    sys.exit(run(args).value)

  def run(args: Array[String]): ExitCode =
    try
      val settings = FormosaConfig.load(Paths.get(".formosa"))
      Logger.setLevel(settings.logLevel)
      val core = Core(
        client = settings.client,
        timeoutSeconds = settings.timeoutSeconds,
        buildArtifacts = settings.buildArtifacts
      )

      val context = CliContext(
        runFile = RunFileCliContext(runFile(core)),
        crystallize = CrystallizeCliContext(path => crystallize(core, path)),
        parse = ParseCliContext(path => parse(path)),
        test = TestCliContext(path => test(core, path)),
        bundleStdlib = BundleStdlibCliContext(bundleStdlib(core))
      )

      CLI(core, context).parse(args.toList) match
        case Right(_) => ExitCode.SUCCESS
        case Left(report) =>
          Console.err.println(DiagnosticRenderer.render(report))
          ExitCode.ERROR
    catch
      case NonFatal(error) =>
        Console.err.println(
          DiagnosticRenderer.render(
            DiagnosticReport.one(
              Diagnostic(DiagnosticDomain.internal, Option(error.getMessage).getOrElse(error.getClass.getSimpleName))
            )
          )
        )
        ExitCode.ERROR

  private def test(core: Core, path: Path) = {
    validateProgramPath(path) match
      case Right(programPath) => Parser.parseProgramDef(programPath).flatMap(TestRunner.run(core))
      case Left(message) =>
        Left(
          DiagnosticReport.one(
            Diagnostic(
              DiagnosticDomain.internal,
              message,
              Some(SourceRef(path.toAbsolutePath.normalize().toString, 1))
            )
          )
        )
  }

  private def parse(path: Path) = {
    validateProgramPath(path) match
      case Right(programPath) => printProgramDef(programPath)
      case Left(message) =>
        Left(
          DiagnosticReport.one(
            Diagnostic(
              DiagnosticDomain.internal,
              message,
              Some(SourceRef(path.toAbsolutePath.normalize().toString, 1))
            )
          )
        )
  }

  private def crystallize(core: Core, path: Path) = {
    validateProgramPath(path) match
      case Right(programPath) =>
        Parser.parseProgramDef(programPath).flatMap(Crystalliser.crystallize(core)).map(_ => ())
      case Left(message) =>
        Left(
          DiagnosticReport.one(
            Diagnostic(
              DiagnosticDomain.internal,
              message,
              Some(SourceRef(path.toAbsolutePath.normalize().toString, 1))
            )
          )
        )
  }

  private def runFile(core: Core)(file: Path, args: List[String]): Result[Unit] =
    validateProgramPath(file) match
      case Left(message) =>
        Left(
          DiagnosticReport.one(
            Diagnostic(DiagnosticDomain.internal, message, Some(SourceRef(file.toAbsolutePath.normalize().toString, 1)))
          )
        )
      case Right(programPath) =>
        Parser.parseProgramDef(programPath).flatMap { program =>
          program.orderedFlows
            .find(_.name.equalsIgnoreCase("main"))
            .map(_ => ())
            .toRight(
              DiagnosticReport.one(
                Diagnostic(
                  DiagnosticDomain.internal,
                  "No MAIN flow found. Available flows: " + program.flows.map(_.name).mkString(", ")
                )
              )
            )
            .flatMap { _ =>
              val binaryPath = core.formosaBaseDir.resolve("build").resolve("main")
              if !Files.isExecutable(binaryPath) then
                Left(
                  DiagnosticReport.one(
                    Diagnostic(DiagnosticDomain.internal, s"Binary not found at $binaryPath. Run 'crystallize' first.")
                  )
                )
              else
                val output = Process(Seq(binaryPath.toString) ++ args).!!
                Logger.info("run", s"output:\n$output")
                Right(())
            }
        }

  private def printProgramDef(file: Path): Result[Unit] =
    Parser.parseProgramDef(file).map { program =>
      Logger.info(
        "parse",
        s"${program.structs.length} struct(s), ${program.blocks.length} block(s), ${program.builtins.length} builtin(s), ${program.generatedCallables.length} generated callable(s), ${program.flows.length} flow(s)"
      )

      program.structs.foreach(struct =>
        Logger
          .info("parse", s"Struct: ${struct.name} { ${struct.fields.map(f => s"${f.name}: ${f.tpe}").mkString(", ")} }")
      )

      program.blocks.foreach(block => Logger.info("parse", block.show()))
      program.builtins.foreach(builtin => Logger.info("parse", builtin.show()))
      program.generatedCallables.foreach(generated => Logger.info("parse", s"Generated: ${generated.name} from ${generated.path}"))

      if program.flows.nonEmpty then
        program.flows.foreach(flow => Logger.info("parse", flow.show()))
        program.orderedFlows.foreach(flow => Logger.debug("parse-anf", flow.show()))
    }

  private def bundleStdlib(core: Core)(): Result[Unit] =
    given ExecutionContext = ExecutionContext.global

    val stdlibRoot = Paths.get("src", "main", "resources", "stdlib")
    val bundledDir = stdlibRoot.resolve("bundled")

    Logger.info("stdlib", s"bundling stdlib modules from $stdlibRoot")

    new StdlibBundler(
      core.blockStorage,
      core.compiler,
      core.buildDir,
      core.timeoutSeconds
    ).bundle(stdlibRoot, bundledDir)

    Logger.info("stdlib", s"wrote bundled stdlib artifacts to $bundledDir")
    Right(())
