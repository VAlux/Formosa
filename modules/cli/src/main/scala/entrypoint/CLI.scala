package entrypoint

import cats.syntax.all.*
import com.monovore.decline.{Command, Opts}
import entrypoint.CliContext.{BundleStdlibCliContext, CrystallizeCliContext, ParseCliContext, RunFileCliContext, TestCliContext}
import lang.{Diagnostic, DiagnosticDomain, DiagnosticReport, Result}

import java.nio.file.Path

case class CliContext(
    runFile: RunFileCliContext,
    crystallize: CrystallizeCliContext,
    parse: ParseCliContext,
    test: TestCliContext,
    bundleStdlib: BundleStdlibCliContext
)

object CliContext:
  case class RunFileCliContext(run: (path: Path, flowArgs: List[String]) => Result[Unit])
  case class CrystallizeCliContext(path: Path => Result[Unit])
  case class ParseCliContext(path: Path => Result[Unit])
  case class TestCliContext(path: Path => Result[Unit])
  case class BundleStdlibCliContext(run: () => Result[Unit])

class CLI(val core: Core, val context: CliContext):

  private val file = Opts.argument[Path](metavar = "program.md")

  private val parseCommand: Command[Result[Unit]] =
    Command("parse", "Parse a program file and print its block/flow structure") {
      file.map(context.parse.path)
    }

  private val flowArgs = Opts.arguments[String]("value").orEmpty

  private val runCmd: Command[Result[Unit]] = Command("run", "Execute the binary produced by crystallize for the MAIN flow") {
    (file, flowArgs).mapN(context.runFile.run)
  }

  private val crystallizeCmd: Command[Result[Unit]] =
    Command("crystallize", "Compile blocks via LLM + selected backend and link into an executable artifact") {
      file.map(context.crystallize.path)
    }

  private val testCmd: Command[Result[Unit]] = Command("test", "Run callable Tests suites for the given program") {
    file.map(context.test.path)
  }

  private val bundleStdlibCmd: Command[Result[Unit]] =
    Command("bundle-stdlib", "Refresh bundled stdlib block artifacts for the selected backend") {
      Opts.unit.map(_ => context.bundleStdlib.run())
    }

  private val cli: Command[Result[Unit]] = Command("formosa", "GenAI-based programming language") {
    Opts.subcommand(parseCommand) orElse
      Opts.subcommand(runCmd) orElse
      Opts.subcommand(crystallizeCmd) orElse
      Opts.subcommand(testCmd) orElse
      Opts.subcommand(bundleStdlibCmd)
  }

  def parse(args: List[String]): Result[Unit] =
    cli.parse(args, sys.env) match
      case Right(action) => action
      case Left(help) =>
        Left(
          DiagnosticReport.one(
            Diagnostic(
              DiagnosticDomain.internal,
              help.show
            )
          )
        )
