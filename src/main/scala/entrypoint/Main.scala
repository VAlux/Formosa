package entrypoint

import config.FormosaConfig
import entrypoint.CliContext.{BundleStdlibCliContext, CrystallizeCliContext, ParseCliContext, RunFileCliContext, TestCliContext}
import lang.StdlibBundler
import lang.compiler.{Crystalliser, TestRunner}
import lang.parser.Parser
import logging.Logger

import java.nio.file.{Files, Path, Paths}
import scala.concurrent.ExecutionContext
import scala.sys.process.*

object Main:

  private[entrypoint] def validateProgramPath(path: Path): Either[String, Path] =
    val normalized = path.toAbsolutePath.normalize()
    if Files.isRegularFile(normalized) then Right(normalized)
    else Left(s"Program file not found: $normalized")

  def main(args: Array[String]): Unit =
    val settings = FormosaConfig.load(Paths.get(".formosa"))
    Logger.setLevel(settings.logLevel)
    val core = Core(
      client = settings.client,
      timeoutSeconds = settings.timeoutSeconds,
      buildArtifacts = settings.buildArtifacts
    )

    val context = CliContext(
      runFile = RunFileCliContext(runFile(core)),
      crystallize = CrystallizeCliContext(path =>
        validateProgramPath(path) match
          case Right(programPath) => Crystalliser.crystallize(core)(Parser.parseProgramDef(programPath))
          case Left(message)      => Logger.error("crystallize", message)
      ),
      parse = ParseCliContext(Parser.parseProgramDef),
      test = TestCliContext(path => TestRunner.run(core)(Parser.parseProgramDef(path))),
      bundleStdlib = BundleStdlibCliContext(bundleStdlib(core))
    )

    CLI(core, context).parse(args.toList)

  private def runFile(core: Core)(file: Path, args: List[String]): Unit =
    val program = Parser.parseProgramDef(file)
    program.orderedFlows
      .find(_.name.toLowerCase == "main")
      .orElse {
        sys.error("No MAIN flow found. Available flows: " + program.flows.map(_.name).mkString(", "))
        None
      }
      .foreach { _ =>
        val binaryPath = core.formosaBaseDir.resolve("build").resolve("main")
        if !Files.isExecutable(binaryPath) then sys.error(s"Binary not found at $binaryPath. Run 'crystallize' first.")
        val output = Process(Seq(binaryPath.toString) ++ args).!!
        Logger.info("run", s"output:\n$output")
      }

  private def printProgramDef(file: Path): Unit =
    val program = Parser.parseProgramDef(file)
    Logger.info(
      "parse",
      s"${program.structs.length} struct(s), ${program.blocks.length} block(s), ${program.builtins.length} builtin(s), ${program.flows.length} flow(s)"
    )
    program.structs.foreach(s =>
      Logger.info("parse", s"Struct: ${s.name} { ${s.fields.map(f => s"${f.name}: ${f.tpe}").mkString(", ")} }")
    )
    program.blocks.foreach(block => Logger.info("parse", block.show()))
    program.builtins.foreach(builtin => Logger.info("parse", builtin.show()))
    if program.flows.nonEmpty then
      program.flows.foreach(flow => Logger.info("parse", flow.show()))
      program.orderedFlows.foreach(flow => Logger.debug("parse-anf", flow.show()))
      program.normalizedFlows.foreach(flow => Logger.debug("parse-ir", flow.show()))
    else program.normalizedFlows.foreach(flow => Logger.info("parse", flow.show()))

  private def bundleStdlib(core: Core)(): Unit =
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
