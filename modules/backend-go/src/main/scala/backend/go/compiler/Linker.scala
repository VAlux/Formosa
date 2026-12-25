package lang.compiler

import lang.*
import lang.backend.{ProgramLinker, ToolResult}
import lang.compiler.GoToolchain.CompileResult
import lang.model.flow.OrderedFlow
import lang.model.FormosaType
import _root_.backend.go.GoBackend
import _root_.backend.go.source.GoSourceTemplateEngine
import runtime.GoRuntimeLibrary

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

/** Builds generated flow Go, crystallized block Go, generated helpers, and Go stdlib-backed runtime sources. */
class Linker(goPath: String = GoToolchain.DefaultGoPath) extends ProgramLinker:
  def link(context: LinkerContext): Result[ToolResult] =
    try
      val result = linkUnsafe(context)
      if result.success then Right(ToolResult(result.exitCode, result.stdout, result.stderr))
      else
        Left(
          DiagnosticReport.one(
            Diagnostic(
              DiagnosticDomain.linking,
              s"Linking failed with exit code ${result.exitCode}",
              context.sources.flows.get(context.flow.name),
              Vector(
                DiagnosticDetail("stderr", result.stderr),
                DiagnosticDetail("stdout", result.stdout)
              ).filter(detail => detail.content.nonEmpty)
            )
          )
        )
    catch
      case error: RuntimeException =>
        Left(
          DiagnosticReport.one(
            Diagnostic(
              DiagnosticDomain.linking,
              error.getMessage,
              context.sources.flows.get(context.flow.name)
            )
          )
        )

  private def linkUnsafe(context: LinkerContext): CompileResult =
    Files.createDirectories(context.outputDir)
    cleanGoPackageRoot(context.outputDir)

    context.flow.inputs.foreach { port =>
      if !FormosaType.scalarTypes.contains(port.tpe) then
        sys.error(
          s"""Main flow input '${port.name}' has unsupported type '${port.tpe}'.
             |Non-scalar inputs are not supported for the Main flow.""".stripMargin
        )
    }

    val types = GoSourceTemplateEngine.renderTypesFile(context.structs, context.enums)
    Files.writeString(context.outputDir.resolve("types.go"), types)

    Files.writeString(context.outputDir.resolve("failure.go"), GoRuntimeLibrary.failures)

    val referencedCallees =
      OrderedFlow.getCalleeNames(context.flow) ++ context.allFlows.values.flatMap(OrderedFlow.getCalleeNames)
    val requiredBuiltins = referencedCallees.toList.distinct.flatMap(context.builtinDefs.get)
    GoRuntimeLibrary.render(requiredBuiltins).foreach { source =>
      Files.writeString(context.outputDir.resolve("runtime.go"), source)
    }

    context.allFlows.foreach { case (name, subFlow) =>
      val source = StructuredFlowGoGenerator.renderFlow(
        subFlow,
        context.blockDefs,
        context.builtinDefs,
        context.allFlows,
        context.structs,
        context.generatedDefs,
        checkIndexes = true
      )
      Files.writeString(context.outputDir.resolve(s"${_root_.backend.go.FormosaGoTypeMapping.sanitizeName(name)}_flow.go"), source)
    }

    val mainGo = StructuredFlowGoGenerator.renderMain(
      context.flow,
      context.blockDefs,
      context.builtinDefs,
      context.allFlows,
      context.structs,
      context.generatedDefs
    )
    Files.writeString(context.outputDir.resolve(s"${context.artifactName}_main.go"), mainGo)

    val assetNames = AssetWriter.writeAssets(context).toSet
    assetNames.foreach { name =>
      val loader = GoBackend.assetLoaderArtifact(context.blockDefs(name))
      loader.files.foreach { file =>
        Files.writeString(context.outputDir.resolve(file.path), file.content)
      }
    }

    context.blockArtifacts.foreach { case (name, artifact) =>
      if !assetNames.contains(name) then
        artifact.files.foreach { file =>
          val path =
            if file.path.endsWith(".go") then context.outputDir.resolve(file.path)
            else context.outputDir.resolve(s"${_root_.backend.go.FormosaGoTypeMapping.sanitizeName(name)}.go")
          Option(path.getParent).foreach(Files.createDirectories(_))
          Files.writeString(path, file.content)
        }
    }

    context.generatedDefs.foreach { case (name, generated) =>
      val source = GoSourceTemplateEngine.renderGeneratedCallable(generated, context.structs)
      Files.writeString(context.outputDir.resolve(s"${_root_.backend.go.FormosaGoTypeMapping.sanitizeName(name)}_generated.go"), source)
    }

    val binFile = context.outputDir.resolve(context.artifactName)
    GoToolchain.build(context.outputDir, binFile, goPath)

  private def cleanGoPackageRoot(outputDir: Path): Unit =
    val stream = Files.list(outputDir)
    try
      stream.iterator().asScala.foreach { path =>
        if Files.isRegularFile(path) && path.getFileName.toString.endsWith(".go") then Files.deleteIfExists(path)
      }
    finally stream.close()
