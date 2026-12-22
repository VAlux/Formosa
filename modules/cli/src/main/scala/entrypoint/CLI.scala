package entrypoint

import cats.syntax.all.*
import com.monovore.decline.{Command, Opts}
import entrypoint.CliContext.*
import lang.{Diagnostic, DiagnosticDomain, DiagnosticReport, Result}

import java.nio.file.Path

case class CliContext(
    runFile: RunFileCliContext,
    crystallize: CrystallizeCliContext,
    parse: ParseCliContext,
    test: TestCliContext,
    bundleStdlib: BundleStdlibCliContext,
    verify: VerifyCliContext,
    report: ReportCliContext,
    installSkill: InstallSkillCliContext
)

object CliContext:
  case class RunFileCliContext(run: (path: Path, flowArgs: List[String]) => Result[Unit])
  case class CrystallizeCliContext(run: (Path, Option[Int]) => Result[Unit])
  case class ParseCliContext(path: Path => Result[Unit])
  case class VerifyCliContext(run: (Path, Option[String], Int, Option[Path]) => Result[Unit])
  case class ReportOptions(path: Path, timeout: Int, proofs: Option[Path], json: Boolean, required: List[String])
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

  private val reportCommand: Command[Result[Unit]] =
    Command("report", "Show guarantees, assumptions and evidence for callables reachable from Main") {
      val json = Opts.flag("json", help = "Print a versioned JSON report").orFalse
      val required = Opts.options[String]("require-proven", help = "Require proof of a reachable callable").orEmpty
      (file, solverTimeout, proofs, json, required).mapN(ReportOptions.apply).map(context.report.run)
    }

  private val verifyCommand: Command[Result[Unit]] =
    Command("verify", "Prove pure flow contracts with Z3 and optional explicit proofs") {
      val flow = Opts.option[String]("flow", help = "Verify a single flow and its dependencies").orNone
      (file, flow, solverTimeout, proofs).mapN(context.verify.run)
    }

  private val flowArgs = Opts.arguments[String]("value").orEmpty

  private val runCmd: Command[Result[Unit]] = Command("run", "Execute the binary produced by crystallize for the MAIN flow") {
    (file, flowArgs).mapN(context.runFile.run)
  }

  private val crystallizeCmd: Command[Result[Unit]] =
    Command("crystallize", "Compile blocks via LLM + selected backend and link into an executable artifact") {
      val verified = Opts.flag("verified", help = "Prove contracted blocks with Z3 before lowering")
      val verification = (verified, solverTimeout).mapN((_, seconds) => seconds).orNone
      (file, verification).mapN(context.crystallize.run)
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

  private val cli: Command[Result[Unit]] = Command("formosa", "GenAI-based programming language") {
    Opts.subcommand(parseCommand) orElse
      Opts.subcommand(verifyCommand) orElse
      Opts.subcommand(reportCommand) orElse
      Opts.subcommand(runCmd) orElse
      Opts.subcommand(crystallizeCmd) orElse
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
