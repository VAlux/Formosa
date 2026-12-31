package entrypoint

import config.FormosaConfig
import entrypoint.CliContext.*
import backend.go.GoBackend
import lang.types.Need
import lang.backend.{LanguageBackend, PolicyBundle, PolicyExports}
import lang.*
import lang.compiler.Builder
import lang.parser.Parser
import lang.impact.ImpactReport
import lang.verification.{GuaranteeReport, GuaranteeReporter, ProgramVerifier, VerificationCondition, Verifier}
import _root_.verification.antt.AnttVerifier
import _root_.verification.smt.Z3Verifier
import logging.Logger

import java.nio.file.{Files, Path, Paths}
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
    var exit = ExitCode.SUCCESS
    var reportPath = ""
    def failure(errors: DiagnosticReport): ExitCode =
      if args.headOption.contains("impact") && args.contains("--json") then
        println(ImpactRenderer.json(ImpactReport(reportPath, "", false, false, diagnostics = errors.diagnostics.toList)))
      else if args.headOption.contains("report") && args.contains("--json") then
        val report = GuaranteeReport(reportPath, Nil, Nil, errors.diagnostics.toList, Nil)
        println(ReportRenderer.json(report))
      else Console.err.println(DiagnosticRenderer.render(errors))
      ExitCode.ERROR

    try
      lazy val core =
        val settings = loadSettings()
        Logger.setLevel(settings.logLevel)
        Core(backend = resolveBackend(settings.backendLanguage)
          .fold(e => sys.error(DiagnosticRenderer.render(e)), identity), formosaBaseDir = baseDir)
      val context = CliContext(
        runFile = RunFileCliContext((path, args) => runFile(core)(path, args)),
        build = path => build(Core(backend = GoBackend, formosaBaseDir = baseDir), path),
        parse = ParseCliContext { path =>
          Logger.setLevel(loadSettings().logLevel)
          parse(path)
        },
        verify = VerifyCliContext(verify),
        snapshot = ImpactCommands.snapshot(baseDir),
        exportPolicy = options => PolicyCommands.run(options, resolveBackend),
        impact = options =>
          reportPath = options.path.toString
          ImpactCommands.impact(baseDir, options).map { result =>
            println(if options.json then ImpactRenderer.json(result) else ImpactRenderer.text(result))
            if !result.success then exit = ExitCode.ERROR
          },
        report = ReportCliContext { options =>
          reportPath = options.path.toString
          report(options).map { result =>
            println(if options.json then ReportRenderer.json(result) else ReportRenderer.text(result))
            if !result.success then exit = ExitCode.ERROR
          }
        },
        test = TestCliContext(path => test(core, path)),
        installSkill = InstallSkillCliContext(SkillInstaller.install)
      )

      CLI(context).parse(args.toList) match
        case Right(_)     => exit
        case Left(errors) => failure(errors)
    catch
      case NonFatal(error) =>
        val message = Option(error.getMessage).getOrElse(error.getClass.getSimpleName)
        failure(DiagnosticReport.one(Diagnostic(DiagnosticDomain.internal, message)))

  private def offlineVerification[A](
      path: Path, timeoutSeconds: Int, proofFile: Option[Path], reporting: Boolean
  )(run: (ProgramDef, Verifier) => Result[A]): Result[A] =
    if timeoutSeconds <= 0 then Result.failure(DiagnosticDomain.verification, "--timeout must be positive")
    else validateProgramPath(path) match
      case Left(message) => Result.failure(DiagnosticDomain.verification, message, Some(SourceRef(path.toString, 1)))
      case Right(file) =>
        if !reporting then println(s"Verifying $path")
        val automatic = new Z3Verifier(timeoutSeconds)
        for
          program <- Parser.parseProgramDef(file)
          verifier <- proofFile match
            case None => Right(automatic)
            case Some(file) if reporting => Right(reportVerifier(automatic, Some(file), timeoutSeconds))
            case Some(file) => AnttVerifier.load(file, timeoutSeconds).map(Verifier.route(automatic, _))
          result <- run(program, verifier)
        yield result

  private[entrypoint] def reportVerifier(
      automatic: Verifier, proofs: Option[Path], timeout: Int
  ): Verifier = proofs match
    case None => automatic
    case Some(file) =>
      // A missing checker or unreadable proof file affects only the goals that request it.
      val explicit = new Verifier:
        private lazy val checker = AnttVerifier.load(file, timeout)
        def verify(condition: VerificationCondition) = checker.flatMap(_.verify(condition))
      Verifier.route(automatic, explicit)

  private[entrypoint] def guarantees(
      program: ProgramDef, options: ReportOptions, verifier: Verifier,
      library: Boolean, bundle: Option[PolicyBundle] = None
  ): Result[GuaranteeReport] =
    GuaranteeReporter.collect(
      program, options.path.toString, verifier, options.required,
      trustedInfrastructure = bundle.map(_.exporter.trustedInfrastructure)
        .getOrElse(List("IR lowering", "Go compiler", "runtime")),
      library = library, exported = bundle.map(_.identity)
    ).map { result =>
      if options.proofs.isDefined && !result.callables.exists(_.properties.exists(_.explicitProof.isDefined)) then
        val error = Diagnostic(DiagnosticDomain.verification, "No selected flow requires an explicit @proof")
        result.copy(diagnostics = result.diagnostics :+ error)
      else result
    }

  private def report(options: ReportOptions): Result[GuaranteeReport] = options.exported match
    case None =>
      offlineVerification(options.path, options.timeout, options.proofs, reporting = true) {
        (program, verifier) =>
          guarantees(program, options, verifier, library = false)
      }
    case Some(directory) =>
      val automatic = new Z3Verifier(options.timeout)
      for
        _ <- Either.cond(options.timeout > 0, (),
          DiagnosticReport.one(Diagnostic(DiagnosticDomain.verification, "--timeout must be positive")))
        program <- PolicyCommands.parse(options.path)
        bundle <- PolicyExports.open(program, directory, resolveBackend)
        result <- guarantees(bundle.selection.release, options,
          reportVerifier(automatic, options.proofs, options.timeout), library = false, bundle = Some(bundle))
      yield result

  private def verify(
      path: Path, flow: Option[String], timeoutSeconds: Int, proofFile: Option[Path]
  ): Result[Unit] =
    offlineVerification(path, timeoutSeconds, proofFile, reporting = false) {
      (program, verifier) =>
        for
          report <- ProgramVerifier.verify(program, verifier, flow)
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
          def count(n: Int, noun: String): String = s"$n $noun${if n == 1 then "" else "s"}"
          val verified = count(report.flows.size, "flow")
          println(s"\nVerified $verified.")
    }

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

  private def build(core: Core, path: Path) = {
    validateProgramPath(path) match
      case Right(programPath) =>
        Parser.parseProgramDef(programPath).flatMap(Builder.build(core))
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
                  "No MAIN flow found. Available flows: " + program.source.flows.map(_.name).mkString(", ")
                )
              )
            )
            .flatMap { _ =>
              val binaryPath = core.formosaBaseDir.resolve("build").resolve(core.backend.id.value).resolve("main")
              if !Files.isExecutable(binaryPath) then
                Left(
                  DiagnosticReport.one(
                    Diagnostic(DiagnosticDomain.internal, s"Binary not found at $binaryPath. Run 'formosa build' first.")
                  )
                )
              else
                // Programs own the terminal while they run, so interactive input and live output work.
                val code = ProcessBuilder((binaryPath.toString +: args)*).inheritIO().start().waitFor()
                if code == 0 then Right(())
                else
                  Left(
                    DiagnosticReport.one(
                      Diagnostic(DiagnosticDomain.internal, s"Program exited with code $code")
                    )
                  )
            }
        }

  private def printProgramDef(file: Path): Result[Unit] =
    Parser.parseProgramDef(file).map { program =>
      Logger.info(
        "parse",
        s"${program.structs.length} struct(s), ${program.staticAssets.length} static asset(s), ${program.builtins.length} builtin(s), ${program.generatedCallables.length} generated callable(s), ${program.flows.length} flow(s)"
      )

      program.constants.foreach(c => println(c.render))
      program.enums.foreach(e => println(s"enum ${e.id}\n  ${e.variants.mkString("\n  ")}"))
      program.structs.foreach(struct =>
        Logger
          .info("parse", s"Struct: ${struct.name} { ${struct.fields.map(f => s"${f.name}: ${f.tpe}").mkString(", ")} }")
      )

      program.staticAssets.foreach(asset => Logger.info("parse", asset.show()))
      program.builtins.foreach(builtin => Logger.info("parse", builtin.show()))
      program.generatedCallables.foreach(generated => Logger.info("parse", s"Generated: ${generated.name} from ${generated.path}"))

      if program.flows.nonEmpty then
        program.flows.foreach(flow => Logger.info("parse", flow.show()))
      program.source.flows.filter(_.isTemplate).foreach { flow =>
        val name = if flow.params.isEmpty then flow.name else flow.params.mkString(s"${flow.name}<", ", ", ">")
        val inputs = flow.inputs.map(p => s"${p.name}: ${p.tpe}").mkString(", ")
        val needs = program.source.needs.get(flow.name).fold("")(n => s"\n  needs=${Need.render(n)}")
        Logger.info("parse", s"Copied for each use: $name($inputs) -> ${flow.output.name}: ${flow.output.tpe}$needs")
      }
      if program.flows.nonEmpty then
        program.orderedFlows.foreach(flow => Logger.debug("parse-anf", flow.show()))
    }

  private val backends = List[LanguageBackend](GoBackend).map(b => b.id.value -> b).toMap

  private def resolveBackend(id: String): Result[LanguageBackend] =
    backends.get(id.trim.toLowerCase(java.util.Locale.ROOT)).toRight(DiagnosticReport.one(Diagnostic(
      DiagnosticDomain.compiling,
      s"Unsupported backend language '$id'. Available backends: ${backends.keys.toList.sorted.mkString(", ")}"
    )))
