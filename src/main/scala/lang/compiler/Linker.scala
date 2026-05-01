package lang.compiler

import lang.*
import lang.compiler.GoToolchain.CompileResult
import lang.compiler.LinkerContextValidator.LinkerValidationError
import lang.model.flow.Flow.StructDef
import lang.model.flow.OrderedFlow
import lang.model.{BlockDef, BuiltinDef, FormosaType, GeneratedCallableDef, Port}
import lang.source.SourceTemplateEngine
import runtime.GoRuntimeLibrary

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

/** All inputs required to build one Formosa program into a native binary. */
case class LinkerContext(
    flow: OrderedFlow,
    blockDefs: Map[String, BlockDef],
    builtinDefs: Map[String, BuiltinDef],
    generatedDefs: Map[String, GeneratedCallableDef] = Map.empty,
    blockSources: Map[String, String],
    allFlows: Map[String, OrderedFlow],
    structs: List[StructDef] = Nil,
    outputDir: Path,
    binaryName: String,
    sources: ProgramSources = ProgramSources.empty
)

/** Validation hook for linker contexts before native Go compilation. */
trait LinkerContextValidator:
  def validate(context: LinkerContext): List[LinkerValidationError]

object LinkerContextValidator:
  private val mainFlowStructTypeInputValidator = new LinkerContextValidator:
    private def formatErrorMessage(port: Port): String =
      s"""Main flow input '${port.name}' has unsupported type '${port.tpe}'.
         |Non-scalar CLI inputs are not supported for the Main flow.""".stripMargin

    override def validate(context: LinkerContext): List[LinkerValidationError] =
      context.flow.inputs.flatMap { port =>
        if !FormosaType.scalarTypes.contains(port.tpe)
        then Some(LinkerValidationError(formatErrorMessage(port)))
        else None
      }

  case class LinkerValidationError(message: String)

/** Builds generated flow Go, crystallized block Go, generated helpers, and Go stdlib-backed runtime sources. */
class Linker(goPath: String = GoToolchain.DefaultGoPath):
  def link(context: LinkerContext): Result[CompileResult] =
    try
      val result = linkUnsafe(context)
      if result.success then Right(result)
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

    Files.writeString(context.outputDir.resolve("types.go"), SourceTemplateEngine.renderTypesFile(context.structs))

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
        context.generatedDefs
      )
      Files.writeString(context.outputDir.resolve(s"${lang.FormosaGoTypeMapping.sanitizeName(name)}_flow.go"), source)
    }

    val mainGo = StructuredFlowGoGenerator.renderMain(
      context.flow,
      context.blockDefs,
      context.builtinDefs,
      context.allFlows,
      context.structs,
      context.generatedDefs
    )
    Files.writeString(context.outputDir.resolve(s"${context.binaryName}_main.go"), mainGo)

    context.blockSources.foreach { case (name, src) =>
      Files.writeString(context.outputDir.resolve(s"${lang.FormosaGoTypeMapping.sanitizeName(name)}.go"), src)
    }

    context.generatedDefs.foreach { case (name, generated) =>
      val source = SourceTemplateEngine.renderGeneratedCallable(generated, context.structs)
      Files.writeString(context.outputDir.resolve(s"${lang.FormosaGoTypeMapping.sanitizeName(name)}_generated.go"), source)
    }

    val binFile = context.outputDir.resolve(context.binaryName)
    GoToolchain.build(context.outputDir, binFile, goPath)

  private def cleanGoPackageRoot(outputDir: Path): Unit =
    val stream = Files.list(outputDir)
    try
      stream.iterator().asScala.foreach { path =>
        if Files.isRegularFile(path) && path.getFileName.toString.endsWith(".go") then Files.deleteIfExists(path)
      }
    finally stream.close()
