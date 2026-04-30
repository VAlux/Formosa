package lang.compiler

import lang.*
import lang.FormosaTypeMapping.*
import lang.compiler.ClangCompiler.CompileResult
import lang.compiler.LinkerContextValidator.LinkerValidationError
import lang.model.flow.Flow.StructDef
import lang.model.flow.OrderedFlow
import lang.model.{BlockDef, BuiltinDef, FormosaType, GeneratedCallableDef, Port}
import lang.source.{SourceTemplateEngine, WebSourceGenerator}
import prompt.CGenerationPrompt
import runtime.{ProviderManifest, ProviderSelector}
import shared.CompositeProcessLogger

import java.nio.file.{Files, Path}
import scala.sys.process.*

/** All inputs required to link one Formosa program into a native binary.
  *
  * The selected [[flow]] is emitted as the native `main` entrypoint. [[allFlows]] contains non-Main ordered flows that
  * must be emitted as C functions, [[blockSources]] contains crystallized block C, and bundled runtime providers are
  * selected automatically from the host OS.
  */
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

/** Validation hook for linker contexts before native C compilation. */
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

  /** Human-readable linker validation error. */
  case class LinkerValidationError(message: String)

/** Links generated flow C, crystallized block C, and selected runtime provider C into one native binary.
  *
  * The linker emits structured C from [[OrderedFlow]], writes one translation unit for the Main flow and each non-Main
  * sub-flow, copies crystallized block sources, resolves provider manifests for required builtins, then invokes clang.
  */
class Linker(clangPath: String = "clang"):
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

    val structMap = context.structs.map(struct => struct.name -> struct).toMap
    val allProgramTypes =
      context.structs.flatMap(_.fields.map(_.tpe)) ++
        context.blockDefs.values.flatMap(block => block.inputs.map(_.tpe) :+ block.output.tpe) ++
        context.builtinDefs.values.flatMap(block => block.inputs.map(_.tpe) :+ block.output.tpe) ++
        context.generatedDefs.values.flatMap(generated => generated.inputs.map(_.tpe) :+ generated.output.tpe) ++
        context.allFlows.values.flatMap(flow => flow.inputs.map(_.tpe) :+ flow.output.tpe) ++
        context.flow.inputs.map(_.tpe) :+ context.flow.output.tpe
    val needsTypesHeader =
      context.structs.nonEmpty ||
        FormosaType.collectArrayTypes(allProgramTypes).nonEmpty ||
        FormosaType.containsBytes(allProgramTypes, structMap)

    // Validate Main flow has no non-scalar typed inputs (no CLI composite parsing).
    context.flow.inputs.foreach { p =>
      if !FormosaType.scalarTypes.contains(p.tpe) then
        sys.error(
          s"""Main flow input '${p.name}' has unsupported type '${p.tpe}'.
             |Non-scalar inputs are not supported for the Main flow.""".stripMargin
        )
    }

    // Write shared types header if there are any structs or array wrapper types.
    val typesHeader = context.outputDir.resolve("types.h")
    val renderedTypesHeader = SourceTemplateEngine.renderTypesHeader(context.structs, allProgramTypes)
    Files.writeString(typesHeader, renderedTypesHeader)
    val includeTypes = if needsTypesHeader then "#include \"types.h\"\n" else ""

    val referencedCallees =
      OrderedFlow.getCalleeNames(context.flow) ++ context.allFlows.values.flatMap(OrderedFlow.getCalleeNames)
    val requiredBuiltins = referencedCallees.toList.distinct.flatMap(context.builtinDefs.get)
    val providerSources = requiredBuiltins
      .groupBy(_.provider)
      .flatMap { case (family, builtins) =>
        val implementation = ProviderSelector.implementationFor(family)
        val (manifest, sourcePaths) = ProviderManifest.materializeSources(family, implementation, context.outputDir)
        builtins.foreach { builtin =>
          if !manifest.builtins.exists(_.name == builtin.name) then
            sys.error(
              s"Provider '$family/$implementation' does not export builtin '${builtin.name}' required by the program"
            )
        }
        sourcePaths
      }
      .toSeq

    val flowFiles = context.allFlows.map { case (name, subFlow) =>
      val src = StructuredFlowCGenerator.renderFlow(
        subFlow,
        context.blockDefs,
        context.builtinDefs,
        context.allFlows,
        context.structs,
        includeTypes,
        context.generatedDefs
      )
      val flowSourceFile = context.outputDir.resolve(s"${CGenerationPrompt.sanitizeName(name)}_flow.c")
      Files.writeString(flowSourceFile, src)
      flowSourceFile
    }.toSeq

    val mainC = StructuredFlowCGenerator.renderMain(
      context.flow,
      context.blockDefs,
        context.builtinDefs,
        context.allFlows,
        context.structs,
        includeTypes,
        context.generatedDefs
      )
    val mainFile = context.outputDir.resolve(s"${context.binaryName}_main.c")
    Files.writeString(mainFile, mainC)

    // Write block source files. When structs or arrays are present, strip inline typedefs that were embedded during
    // validation while preserving the block's own standard-library includes.
    val inlineTypedefs = SourceTemplateEngine.renderStructTypedefs(context.structs, allProgramTypes)
    val blockFiles = context.blockSources.map { case (name, src) =>
      val file = context.outputDir.resolve(s"${CGenerationPrompt.sanitizeName(name)}.c")
      val content =
        if context.structs.nonEmpty
        then normalizeBlockSource(src, includeTypes, inlineTypedefs)
        else src
      Files.writeString(file, content)
      file
    }.toSeq

    val generatedFiles = context.generatedDefs.map { case (name, generated) =>
      val file = context.outputDir.resolve(s"${CGenerationPrompt.sanitizeName(name)}_generated.c")
      Files.writeString(file, WebSourceGenerator.renderGeneratedCallable(generated, context.structs, includeTypes))
      file
    }.toSeq

    val binFile = context.outputDir.resolve(context.binaryName)
    val allSources =
      blockFiles.map(_.toString) ++ generatedFiles.map(_.toString) ++ flowFiles.map(_.toString) ++
        providerSources.map(_.toString) :+ mainFile.toString

    val CompositeProcessLogger(stdout, stderr, logger) = CompositeProcessLogger()

    val exitCode =
      try
        Process(
          Seq(clangPath, "-std=c23", "-I", context.outputDir.toString) ++ allSources ++ Seq("-o", binFile.toString)
        ).!(logger)
      catch
        case _: java.io.IOException =>
          return CompileResult(
            127,
            "",
            s"clang not found at '$clangPath'. Install Clang or set clang-path in .formosa/config.yaml"
          )

    CompileResult(exitCode, stdout.toString.trim, stderr.toString.trim)

  private def normalizeBlockSource(src: String, includeTypes: String, inlineTypedefs: String): String =
    val preamble = normalizedBlockIncludes(src, includeTypes)
    val strippedBody = LLMCompiler.stripKnownBoilerplate(src.replace(inlineTypedefs, ""), inlineTypedefs)
    List(preamble, strippedBody).filter(_.nonEmpty).mkString("\n")

  private def normalizedBlockIncludes(src: String, includeTypes: String): String =
    val sharedTypeIncludes = includeTypes.linesIterator.map(_.trim).filter(_.nonEmpty).toList
    val sourceIncludes = """(?m)^\s*#include\s+([<"][^>"]+[>"])\s*$""".r
      .findAllMatchIn(src)
      .map(_.matched.trim)
      .filterNot(_ == "#include \"types.h\"")
      .toList

    (sharedTypeIncludes ++ sourceIncludes).distinct.mkString("\n")
