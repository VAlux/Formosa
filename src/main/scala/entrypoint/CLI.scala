package entrypoint

import cats.syntax.all.*
import com.monovore.decline.{Command, Opts}
import entrypoint.CliContext.{BundleStdlibCliContext, CrystallizeCliContext, ParseCliContext, RunFileCliContext, TestCliContext}
import logging.Logger

import java.nio.file.Path

case class CliContext(
    runFile: RunFileCliContext,
    crystallize: CrystallizeCliContext,
    parse: ParseCliContext,
    test: TestCliContext,
    bundleStdlib: BundleStdlibCliContext
)

object CliContext:
  case class RunFileCliContext(run: (path: Path, flowArgs: List[String]) => Unit)
  case class CrystallizeCliContext(path: Path => Unit)
  case class ParseCliContext(path: Path => Unit)
  case class TestCliContext(path: Path => Unit)
  case class BundleStdlibCliContext(run: () => Unit)

class CLI(val core: Core, val context: CliContext):

  private val file = Opts.argument[Path](metavar = "program.md")

  private val parseCommand: Command[Unit] =
    Command("parse", "Parse a program file and print its block/flow structure") {
      file.map(context.parse.path)
    }

  private val flowArgs = Opts.arguments[String]("value").orEmpty

  private val runCmd: Command[Unit] = Command("run", "Execute the binary produced by crystallize for the MAIN flow") {
    (file, flowArgs).mapN(context.runFile.run)
  }

  private val crystallizeCmd: Command[Unit] =
    Command("crystallize", "Compile blocks via LLM + clang and link into a native binary") {
      file.map(context.crystallize.path)
    }

  private val testCmd: Command[Unit] = Command("test", "Run callable Tests suites for the given program") {
    file.map(context.test.path)
  }

  private val bundleStdlibCmd: Command[Unit] =
    Command("bundle-stdlib", "Refresh bundled stdlib block artifacts under src/main/resources/stdlib/bundled") {
      Opts.unit.map(_ => context.bundleStdlib.run())
    }

  private val cli: Command[Unit] = Command("formosa", "GenAI-based programming language") {
    Opts.subcommand(parseCommand) orElse
      Opts.subcommand(runCmd) orElse
      Opts.subcommand(crystallizeCmd) orElse
      Opts.subcommand(testCmd) orElse
      Opts.subcommand(bundleStdlibCmd)
  }

  def parse(args: List[String]): Unit =
    cli.parse(args, sys.env) match
      case Right(action) => action
      case Left(help) =>
        Logger.error("main", help.show)
        sys.exit(if help.errors.isEmpty then 0 else 1)
