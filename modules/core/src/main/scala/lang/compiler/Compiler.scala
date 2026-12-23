package lang.compiler

import lang.backend.BlockCompiler
import lang.model.flow.OrderedFlow
import lang.model.flow.Flow.StructDef
import lang.model.{BlockDef, BuiltinDef, GeneratedCallableDef, Port, FormosaType}

import java.nio.file.Path

trait Compiler extends BlockCompiler

/** Backend-neutral inputs required to build one Formosa program artifact. */
case class LinkerContext(
    flow: OrderedFlow,
    blockDefs: Map[String, BlockDef],
    builtinDefs: Map[String, BuiltinDef],
    generatedDefs: Map[String, GeneratedCallableDef] = Map.empty,
    blockArtifacts: Map[String, lang.backend.GeneratedArtifact],
    allFlows: Map[String, OrderedFlow],
    structs: List[StructDef] = Nil,
    outputDir: Path,
    artifactName: String,
    sources: lang.ProgramSources = lang.ProgramSources.empty,
    enums: List[FormosaType.Finite] = Nil
)

/** Validation hook for linker contexts before backend compilation. */
trait LinkerContextValidator:
  def validate(context: LinkerContext): List[LinkerContextValidator.LinkerValidationError]

object LinkerContextValidator:
  val mainFlowScalarInputValidator: LinkerContextValidator = new LinkerContextValidator:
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
