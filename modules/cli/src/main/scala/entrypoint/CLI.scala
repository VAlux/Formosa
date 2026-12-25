package entrypoint

import cats.syntax.all.*
import com.monovore.decline.{Command, Opts}
import entrypoint.CliContext.*
import lang.{Diagnostic, DiagnosticDomain, DiagnosticReport, Result}

import java.nio.file.Path

case class CliContext(
    runFile: RunFileCliContext,
    crystallize: CrystallizeCliContext,
    build: Path => Result[Unit],
    implement: ImplementOptions => Result[Unit],
    parse: ParseCliContext,
    test: TestCliContext,
    bundleStdlib: BundleStdlibCliContext,
    verify: VerifyCliContext,
    report: ReportCliContext,
    exportPolicy: ExportOptions => Result[Unit],
    snapshot: (Path, Option[Path]) => Result[Unit],
    impact: ImpactOptions => Result[Unit],
    installSkill: InstallSkillCliContext
)

object CliContext:
  case class RunFileCliContext(run: (path: Path, flowArgs: List[String]) => Result[Unit])
  case class CrystallizeCliContext(run: (Path, Option[Int]) => Result[Unit])
  case class ImplementOptions(path: Path, sources: List[String], verified: Boolean, timeout: Int, json: Boolean)
  case class ParseCliContext(path: Path => Result[Unit])
  case class VerifyCliContext(run: (Path, Option[String], Int, Option[Path]) => Result[Unit])
  case class ImpactOptions(
      path: Path, baseline: Option[Path], json: Boolean, recheck: Boolean, timeout: Option[Int], proofs: Option[Path]
  )
  case class ReportOptions(
      path: Path, timeout: Int, proofs: Option[Path], json: Boolean, required: List[String],
      exported: Option[Path] = None
  )
  case class ExportOptions(
      path: Path, output: Path, backend: Option[String], flow: Option[String], name: Option[String],
      replacements: List[String], from: Option[Path]
  )
  case class ReportCliContext(run: ReportOptions => Result[Unit])
  case class TestCliContext(path: Path => Result[Unit])
  case class BundleStdlibCliContext(run: () => Result[Unit])
  case class InstallSkillCliContext(run: (Path, Boolean) => Result[Unit])

class CLI(val context: CliContext):

  private val file = Opts.argument[Path](metavar = "program.fz")

  private val parseCommand: Command[Result[Unit]] =
    Command("parse", "Parse a program file and print its block/flow structure") {
      file.map(context.parse.path)
    }

  private val solverTimeout =
    Opts.option[Int]("timeout", help = "Seconds per solver query (default 10)").withDefault(10)

  private val proofs = Opts.option[Path]("proofs", help = "Check named @proof terms with experimental AnTT").orNone

  private val snapshotCommand = Command("snapshot", "Save a dependency baseline before editing") {
    val output = Opts.option[Path]("output", help = "Write a portable JSON snapshot to this file").orNone
    (file, output).mapN(context.snapshot)
  }

  private val impactCommand = Command("impact", "Preview changes since a saved snapshot offline") {
    val baseline = Opts.option[Path]("baseline", help = "Read a specific snapshot file").orNone
    val json = Opts.flag("json", help = "Print a versioned JSON report").orFalse
    val recheck = Opts.flag("recheck", help = "Check current guarantees with the local verifier").orFalse
    val timeout = Opts.option[Int]("timeout", help = "Seconds per solver query with --recheck (default 10)").orNone
    (file, baseline, json, recheck, timeout, proofs).mapN(ImpactOptions.apply).map(context.impact)
  }

  private val exportCommand = Command("export", "Build and test an importable policy library offline") {
    val output = Opts.option[Path]("out", help = "Dedicated output directory")
    val backend = Opts.option[String]("backend", help = "Target backend for a new export").orNone
    val flow = Opts.option[String]("flow", help = "Pure policy flow to export").orNone
    val name = Opts.option[String]("name", help = "Library name").orNone
    val replace = Opts.options[String]("replace", help = "Bind one CALLABLE=PATH").orEmpty
    val from = Opts.option[Path]("from", help = "Restore an existing export and rerun its examples").orNone
    (file, output, backend, flow, name, replace, from).mapN(ExportOptions.apply).map(context.exportPolicy)
  }

  private val reportCommand: Command[Result[Unit]] =
    Command("report", "Show guarantees, assumptions and evidence for an application or export") {
      val json = Opts.flag("json", help = "Print a versioned JSON report").orFalse
      val required = Opts.options[String]("require-proven", help = "Require proof of a reachable callable").orEmpty
      val exported = Opts.option[Path]("export", help = "Check a specific exported library").orNone
      (file, solverTimeout, proofs, json, required, exported).mapN(ReportOptions.apply).map(context.report.run)
    }

  private val verifyCommand: Command[Result[Unit]] =
    Command("verify", "Prove pure flow contracts with Z3 and optional explicit proofs") {
      val flow = Opts.option[String]("flow", help = "Verify a single flow and its dependencies").orNone
      (file, flow, solverTimeout, proofs).mapN(context.verify.run)
    }

  private val flowArgs = Opts.arguments[String]("value").orEmpty

  private val runCmd: Command[Result[Unit]] = Command("run", "Execute the last binary produced by build or crystallize") {
    (file, flowArgs).mapN(context.runFile.run)
  }

  private val crystallizeCmd: Command[Result[Unit]] =
    Command("crystallize", "Compile blocks via LLM + selected backend and link into an executable artifact") {
      val verified = Opts.flag("verified", help = "Prove contracted blocks with Z3 before lowering")
      val verification = (verified, solverTimeout).mapN((_, seconds) => seconds).orNone
      (file, verification).mapN(context.crystallize.run)
    }

  private val buildCmd: Command[Result[Unit]] =
    Command("build", "Link an executable from cached and bundled blocks without calling a model") {
      file.map(context.build)
    }

  private val implementCmd: Command[Result[Unit]] =
    Command("implement", "List blocks that need code, or check and store code you wrote. Never calls a model") {
      val sources = Opts.arguments[String](metavar = "NAME=FILE").orEmpty
      val verified = Opts.flag("verified", help = "Read files as scalar IR and prove their contracts with Z3").orFalse
      val json = Opts.flag("json", help = "Print a versioned JSON result").orFalse
      (file, sources, verified, solverTimeout, json).mapN(ImplementOptions.apply).map(context.implement)
    }

  private val testCmd: Command[Result[Unit]] = Command("test", "Run callable Tests suites for the given program") {
    file.map(context.test.path)
  }

  private val bundleStdlibCmd: Command[Result[Unit]] =
    Command("bundle-stdlib", "Refresh bundled stdlib block artifacts for the selected backend") {
      Opts.unit.map(_ => context.bundleStdlib.run())
    }

  private val installSkillCmd: Command[Result[Unit]] =
    Command("install-skill", "Install the Formosa agent skill under the given skills directory") {
      val directory = Opts.argument[Path](metavar = "skills-directory")
      val force = Opts.flag("force", help = "Replace changed files in the formosa skill").orFalse
      (directory, force).mapN(context.installSkill.run)
    }

  private val versionFlag: Opts[Result[Unit]] =
    Opts.flag("version", help = "Print the Formosa version").map(_ => Right(println(s"formosa ${BuildInfo.version}")))

  private val cli: Command[Result[Unit]] = Command("formosa", "GenAI-based programming language") {
    versionFlag orElse
      Opts.subcommand(parseCommand) orElse
      Opts.subcommand(exportCommand) orElse
      Opts.subcommand(verifyCommand) orElse
      Opts.subcommand(reportCommand) orElse
      Opts.subcommand(snapshotCommand) orElse
      Opts.subcommand(impactCommand) orElse
      Opts.subcommand(runCmd) orElse
      Opts.subcommand(crystallizeCmd) orElse
      Opts.subcommand(buildCmd) orElse
      Opts.subcommand(implementCmd) orElse
      Opts.subcommand(testCmd) orElse
      Opts.subcommand(installSkillCmd) orElse
      Opts.subcommand(bundleStdlibCmd)
  }

  def parse(args: List[String]): Result[Unit] =
    cli.parse(args, sys.env) match
      case Right(action) => action
      case Left(help) =>
        Left(
          DiagnosticReport.one(
            Diagnostic(
              if args.headOption.exists(Set("verify", "report")) then DiagnosticDomain.verification
              else DiagnosticDomain.internal,
              help.show
            )
          )
        )
