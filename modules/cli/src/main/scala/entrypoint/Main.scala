package entrypoint

import config.FormosaConfig
import entrypoint.CliContext.*
import backend.go.GoBackend
import lang.backend.LanguageBackend
import lang.*
import lang.compiler.Crystalliser
import lang.parser.Parser
import lang.verification.{ProgramVerifier, Verifier}
import _root_.verification.antt.AnttVerifier
import _root_.verification.smt.Z3Verifier
import logging.Logger
import versioning.cas.{BlockStorage, CasRepository, ProofContext}

import java.nio.file.{Files, Path, Paths}
import scala.concurrent.ExecutionContext
import scala.sys.process.*
import scala.util.control.NonFatal

object Main:

  private[entrypoint] def validateProgramPath(path: Path): Either[String, Path] =
    val normalized = path.toAbsolutePath.normalize()
    if !normalized.toString.endsWith(".fz") then Left(Parser.extensionError(normalized.toString))
    else if Files.isRegularFile(normalized) then Right(normalized)
    else Left(s"Program file not found: $normalized")

  enum ExitCode(val value: Int):
    case SUCCESS extends ExitCode(0)
    case ERROR extends ExitCode(1)

  def main(args: Array[String]): Unit =
    sys.exit(run(args).value)

  def run(args: Array[String]): ExitCode =
    run(args, () => FormosaConfig.load(Paths.get(".formosa")))

  private[entrypoint] def run(
      args: Array[String],
      loadSettings: () => FormosaConfig.Settings,
      baseDir: Path = Paths.get(".formosa")
  ): ExitCode =
    try
      def createCore(solverTimeout: Option[Int]) =
        val settings = loadSettings()
        Logger.setLevel(settings.logLevel)
        Core(
          client = settings.client,
          timeoutSeconds = settings.timeoutSeconds,
          buildArtifacts = settings.buildArtifacts,
          backend = resolveBackend(settings.backendLanguage),
          verifier = solverTimeout.map(seconds => new Z3Verifier(seconds)),
          formosaBaseDir = baseDir
        )

      lazy val core = createCore(None)
      val context = CliContext(
        runFile = RunFileCliContext((path, args) => runFile(core)(path, args)),
        crystallize = CrystallizeCliContext { (path, timeout) =>
          if timeout.exists(_ <= 0) then Result.failure(DiagnosticDomain.verification, "--timeout must be positive")
          else crystallize(createCore(timeout), path)
        },
        parse = ParseCliContext { path =>
          Logger.setLevel(loadSettings().logLevel)
          parse(path)
        },
        verify = VerifyCliContext(verify(baseDir)),
        test = TestCliContext(path => test(core, path)),
        installSkill = InstallSkillCliContext(SkillInstaller.install),
        bundleStdlib = BundleStdlibCliContext(() => bundleStdlib(core)())
      )

      CLI(context).parse(args.toList) match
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

  private def verify(baseDir: Path)(
      path: Path, flow: Option[String], timeoutSeconds: Int, proofFile: Option[Path]
  ): Result[Unit] =
    if timeoutSeconds <= 0 then Result.failure(DiagnosticDomain.verification, "--timeout must be positive")
    else validateProgramPath(path) match
      case Left(message) => Result.failure(DiagnosticDomain.verification, message, Some(SourceRef(path.toString, 1)))
      case Right(file) =>
        println(s"Verifying $path")
        val automatic = new Z3Verifier(timeoutSeconds)
        val storage = BlockStorage(CasRepository(baseDir), GoBackend)
        for
          program <- Parser.parseProgramDef(file)
          verifier <- proofFile match
            case None => Right(automatic)
            case Some(file) => AnttVerifier.load(file, timeoutSeconds).map(Verifier.route(automatic, _))
          proofs = new ProofContext(program, automatic)
          report <- ProgramVerifier.verify(program, verifier, flow, block =>
            storage.tryLoadVerified(block, program.structs, proofs).flatMap(_.artifact.implementation)
          )
          _ <-
            val checked = report.flows.map(_.name).toSet
            val explicit = program.flows.exists(f => checked(f.name) && f.contract.ensures.exists(_.proof.isDefined))
            if proofFile.isDefined && !explicit then
              Result.failure(DiagnosticDomain.verification, "No selected flow requires an explicit @proof")
            else Right(())
        yield
          if proofFile.isDefined then println("Checked explicit proofs with experimental AnTT.")
          report.flows.foreach { proof =>
            println(s"\n  ${proof.name}")
            proof.obligations.foreach(label => println(s"    ✓ $label"))
          }
          if report.assumedBlocks.nonEmpty then
            println("\nAssumed block contracts:")
            report.assumedBlocks.foreach(name => println(s"  $name"))
          def count(n: Int, noun: String): String = s"$n $noun${if n == 1 then "" else "s"}"
          val verified = count(report.flows.size, "flow")
          val assumptions = count(report.assumedBlocks.size, "block assumption")
          println(s"\nVerified $verified under $assumptions.")
          if report.verifiedBlocks.isEmpty then println("Generated block implementations were not checked.")
          else
            println(s"Reverified block IR: ${report.verifiedBlocks.mkString(", ")}.")
            println("Go lowering and compilation remain trusted.")

  private def test(core: Core, path: Path) = {
    validateProgramPath(path) match
      case Right(programPath) => Parser.parseProgramDef(programPath).flatMap(core.testRunner.run(core))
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
              val binaryPath = core.formosaBaseDir.resolve("build").resolve(core.backend.id.value).resolve("main")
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

    val stdlibRoot = Paths.get("modules", "core", "src", "main", "resources", "stdlib")
    val bundledDir = Paths.get("modules", "backend-go", "src", "main", "resources", "formosa-backends", "go", "stdlib", "bundled")

    Logger.info("stdlib", s"bundling stdlib modules from $stdlibRoot")

    core.stdlib.bundle(stdlibRoot, bundledDir, core.blockStorage, core.compiler, core.buildDir, core.timeoutSeconds)

    Logger.info("stdlib", s"wrote bundled stdlib artifacts to $bundledDir")
    Right(())

  private def resolveBackend(id: String): LanguageBackend =
    id.trim.toLowerCase match
      case "go" => GoBackend
      case other =>
        throw RuntimeException(s"Unsupported backend language '$other'. Available backends: go")
