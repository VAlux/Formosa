package lang.compiler

import entrypoint.Core
import lang.*
import logging.Logger

object Builder:
  def build(core: Core)(program: ProgramDef): Result[Unit] =
    ProgramTrace.from(program).flatMap { trace =>
      val context = LinkerContext(
        flow = program.orderedFlows.find(_.name.equalsIgnoreCase("Main")).get,
        assets = trace.staticAssets,
        builtinDefs = trace.builtins,
        generatedDefs = program.generatedCallables.map(g => g.name -> g).toMap,
        allFlows = trace.flows,
        structs = program.structs,
        outputDir = core.formosaBaseDir.resolve("build").resolve(core.backend.id.value),
        artifactName = "main",
        sources = program.sources,
        enums = program.enums
      )
      core.linker.link(context).map { _ =>
        Logger.info("link", s"✓ artifact ready → ${context.outputDir.resolve(context.artifactName)}")
      }
    }
