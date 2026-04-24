package lang.compiler

import lang.*
import lang.FormosaTypeMapping.*
import lang.compiler.ClangCompiler.CompileResult
import lang.compiler.LinkerContextValidator.LinkerValidationError
import lang.source.SourceTemplateEngine
import prompt.CGenerationPrompt
import runtime.{ProviderManifest, ProviderSelector}
import shared.CompositeProcessLogger

import java.nio.file.{Files, Path}
import scala.collection.mutable
import scala.collection.mutable.ListBuffer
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
  * The legacy [[NormalizedFlow]] helpers below remain for compatibility with the original straight-line wire backend.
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
        includeTypes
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
      includeTypes
    )
    val mainFile = context.outputDir.resolve(s"${context.binaryName}_main.c")
    Files.writeString(mainFile, mainC)

    // Write block source files. When structs or arrays are present, strip the inline typedef text that was embedded
    // during validation (so it does not conflict with the shared types.h) and replace the stdint.h include with
    // types.h (which itself includes stdint.h).
    val inlineTypedefs = SourceTemplateEngine.renderStructTypedefs(context.structs, allProgramTypes)
    val blockFiles = context.blockSources.map { case (name, src) =>
      val file = context.outputDir.resolve(s"${CGenerationPrompt.sanitizeName(name)}.c")
      val content =
        if context.structs.nonEmpty
        then src.replace(inlineTypedefs, "").replaceFirst("#include <stdint.h>", includeTypes.stripSuffix("\n"))
        else src
      Files.writeString(file, content)
      file
    }.toSeq

    val binFile = context.outputDir.resolve(context.binaryName)
    val allSources =
      blockFiles.map(_.toString) ++ flowFiles.map(_.toString) ++ providerSources.map(_.toString) :+ mainFile.toString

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

  /** Derives a stable C local variable name for one invocation in the legacy normalized backend. */
  private def invocationWireName(ref: InvocationRef): String =
    val identity = ref.callId.map(_.value).getOrElse(ref.callee)
    s"wire_${CGenerationPrompt.sanitizeName(identity)}"

  /** Collects every callable invocation referenced recursively inside an endpoint expression tree. */
  private def endpointInvocations(endpoint: Endpoint): Set[InvocationRef] = endpoint match
    case Endpoint.Block(name, _, callId) => Set(InvocationRef(name, callId))
    case Endpoint.Struct(fields)         => fields.flatMap { case (_, value) => endpointInvocations(value) }.toSet
    case Endpoint.Field(target, _)       => endpointInvocations(target)
    case Endpoint.Array(items)           => items.flatMap(endpointInvocations).toSet
    case Endpoint.Index(target, index)   => endpointInvocations(target) ++ endpointInvocations(index)
    case _                               => Set.empty

  /** Resolves the output type of a block or compatibility-lowered sub-flow. */
  private def lookupCallableOutputType(
      name: String,
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, NormalizedFlow]
  ): FormosaType =
    blockDefs
      .get(name)
      .map(_.output.tpe)
      .orElse(allFlows.get(name).map(_.output.tpe))
      .getOrElse(sys.error(s"Unknown callable '$name' during endpoint type lookup"))

  private def lookupStructFieldType(
      structType: FormosaType,
      fieldName: String,
      structMap: Map[String, StructDef]
  ): FormosaType =
    structType match
      case FormosaType.Named(name) =>
        structMap
          .get(name)
          .flatMap(_.fields.find(_.name == fieldName).map(_.tpe))
          .getOrElse(sys.error(s"Struct '$name' has no field '$fieldName'"))
      case other =>
        sys.error(s"Field access requires a struct type, got '${other.render}'")

  /** Infers the concrete struct type of a compatibility-backend struct literal. */
  private def inferStructLiteralType(
      fields: List[(String, Endpoint)],
      expectedType: Option[FormosaType],
      flowInputTypes: Map[String, FormosaType],
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, NormalizedFlow],
      structMap: Map[String, StructDef]
  ): FormosaType =
    def isCompatibleWith(structDef: StructDef): Boolean =
      val structFields = structDef.fields.map(_.name).toSet
      val literalFields = fields.map(_._1).toSet
      structFields == literalFields &&
      fields.forall { case (name, endpoint) =>
        val fieldType = lookupStructFieldType(FormosaType.Named(structDef.name), name, structMap)
        endpointType(endpoint, Some(fieldType), flowInputTypes, blockDefs, allFlows, structMap) == fieldType
      }

    expectedType match
      case Some(tpe @ FormosaType.Named(name)) if structMap.contains(name) =>
        val structDef = structMap(name)
        if !isCompatibleWith(structDef) then sys.error(s"Struct literal does not match expected type '${tpe.render}'")
        tpe
      case Some(tpe) =>
        sys.error(s"Expected struct type for struct literal, got '${tpe.render}'")
      case None =>
        val matches = structMap.values.filter(isCompatibleWith).map(_.name).toList
        matches match
          case only :: Nil => FormosaType.Named(only)
          case Nil =>
            val fieldNames = fields.map(_._1).mkString(", ")
            sys.error(s"Could not infer struct literal type from fields {$fieldNames}")
          case many =>
            sys.error(s"Struct literal is ambiguous between types: ${many.sorted.mkString(", ")}")

  /** Infers the concrete fixed-size array type of a compatibility-backend array literal. */
  private def inferArrayLiteralType(
      items: List[Endpoint],
      expectedType: Option[FormosaType],
      flowInputTypes: Map[String, FormosaType],
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, NormalizedFlow],
      structMap: Map[String, StructDef]
  ): FormosaType.Array =
    expectedType match
      case Some(arrayType @ FormosaType.Array(elementType, size)) =>
        if items.length != size then
          sys.error(
            s"Array literal does not match expected type '${arrayType.render}': expected $size item(s), got ${items.length}"
          )
        items.foreach { item =>
          val itemType = endpointType(item, Some(elementType), flowInputTypes, blockDefs, allFlows, structMap)
          if itemType != elementType then
            sys.error(
              s"Array literal element type mismatch: expected '${elementType.render}', got '${itemType.render}'"
            )
        }
        arrayType
      case Some(tpe) =>
        sys.error(s"Expected array type for array literal, got '${tpe.render}'")
      case None =>
        if items.isEmpty then sys.error("Could not infer empty array literal type without an expected type")
        val elementType = endpointType(items.head, None, flowInputTypes, blockDefs, allFlows, structMap)
        items.tail.foreach { item =>
          val itemType = endpointType(item, Some(elementType), flowInputTypes, blockDefs, allFlows, structMap)
          if itemType != elementType then
            sys.error(
              s"Array literal elements must share one type, got '${elementType.render}' and '${itemType.render}'"
            )
        }
        FormosaType.Array(elementType, items.length)

  /** Computes the semantic type of an endpoint expression in the compatibility backend. */
  private def endpointType(
      endpoint: Endpoint,
      expectedType: Option[FormosaType],
      flowInputTypes: Map[String, FormosaType],
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, NormalizedFlow],
      structMap: Map[String, StructDef]
  ): FormosaType = endpoint match
    case Endpoint.In(port) =>
      flowInputTypes.getOrElse(port, sys.error(s"Unknown input port '$port'"))
    case Endpoint.Const(value) =>
      literalType(value)
    case Endpoint.Block(name, _, _) =>
      lookupCallableOutputType(name, blockDefs, allFlows)
    case Endpoint.Struct(fields) =>
      inferStructLiteralType(fields, expectedType, flowInputTypes, blockDefs, allFlows, structMap)
    case Endpoint.Array(items) =>
      inferArrayLiteralType(items, expectedType, flowInputTypes, blockDefs, allFlows, structMap)
    case Endpoint.Field(target, fieldName) =>
      val structType = endpointType(target, None, flowInputTypes, blockDefs, allFlows, structMap)
      lookupStructFieldType(structType, fieldName, structMap)
    case Endpoint.Index(target, index) =>
      if endpointType(
          index,
          Some(FormosaType.Int32),
          flowInputTypes,
          blockDefs,
          allFlows,
          structMap
        ) != FormosaType.Int32
      then sys.error("Array index must be int")
      endpointType(target, None, flowInputTypes, blockDefs, allFlows, structMap) match
        case FormosaType.Array(elementType, _) => elementType
        case other                             => sys.error(s"Indexing requires an array type, got '${other.render}'")
    case Endpoint.Out(port) =>
      sys.error(s"OUT.$port cannot be used as a source expression")

  /** Renders an endpoint expression to C source for the compatibility backend.
    *
    * Arrays are emitted as wrapper-typedef compound literals and indexed through their `.data[...]` field to mirror the
    * representation used by structured code generation and validation.
    */
  private def renderEndpointSource(
      endpoint: Endpoint,
      expectedType: Option[FormosaType],
      flowInputTypes: Map[String, FormosaType],
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, NormalizedFlow],
      structMap: Map[String, StructDef]
  ): String = endpoint match
    case Endpoint.In(port) =>
      s"in_$port"
    case Endpoint.Const(value) =>
      literalToC(value)
    case Endpoint.Block(src, _, callId) =>
      invocationWireName(InvocationRef(src, callId))
    case Endpoint.Struct(fields) =>
      val structType = inferStructLiteralType(fields, expectedType, flowInputTypes, blockDefs, allFlows, structMap)
      val fieldValues = fields.toMap
      val structName = structType match
        case FormosaType.Named(name) => name
        case _ => sys.error(s"Internal: expected Named type from struct literal inference, got ${structType.render}")

      val initializers = structMap(structName).fields
        .map { field =>
          val rendered = renderEndpointSource(
            fieldValues.getOrElse(field.name, sys.error(s"Missing struct literal field '${field.name}'")),
            Some(field.tpe),
            flowInputTypes,
            blockDefs,
            allFlows,
            structMap
          )
          s".${field.name} = $rendered"
        }
        .mkString(", ")
      s"(($structName){ $initializers })"
    case Endpoint.Array(items) =>
      val arrayType = inferArrayLiteralType(items, expectedType, flowInputTypes, blockDefs, allFlows, structMap)
      val renderedItems = items
        .map(item =>
          renderEndpointSource(item, Some(arrayType.elementType), flowInputTypes, blockDefs, allFlows, structMap)
        )
        .mkString(", ")
      s"((${arrayTypeName(arrayType)}){ .data = { $renderedItems } })"
    case Endpoint.Field(target, name) =>
      val targetType = endpointType(target, None, flowInputTypes, blockDefs, allFlows, structMap)
      s"(${renderEndpointSource(target, Some(targetType), flowInputTypes, blockDefs, allFlows, structMap)}).$name"
    case Endpoint.Index(target, index) =>
      val targetType = endpointType(target, None, flowInputTypes, blockDefs, allFlows, structMap)
      targetType match
        case arrayType: FormosaType.Array =>
          s"(${renderEndpointSource(target, Some(arrayType), flowInputTypes, blockDefs, allFlows, structMap)}).data[${renderEndpointSource(index, Some(FormosaType.Int32), flowInputTypes, blockDefs, allFlows, structMap)}]"
        case other =>
          sys.error(s"Indexing requires an array type, got '${other.render}'")
    case Endpoint.Out(port) =>
      sys.error(s"OUT.$port cannot be used as a source expression")

  private def generateMainC(
      flow: NormalizedFlow,
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, NormalizedFlow],
      structNames: Set[String],
      structMap: Map[String, StructDef],
      includeTypes: String
  ): String =
    val invocations = topologicalOrder(flow)
    val inputCount = flow.inputs.size
    val expectedArgc = inputCount + 1
    val flowInputTypes = flow.inputs.map(port => port.name -> port.tpe).toMap

    val externs = SourceTemplateEngine.externDecls(invocations.map(_.callee).distinct, blockDefs, allFlows, structNames)
    val usageArgs: String = SourceTemplateEngine.renderUsageArgs(flow, structNames)
    val inputDecls: String = SourceTemplateEngine.renderInputDeclarations(flow, structNames)

    val calls = callSection(invocations, flow, blockDefs, allFlows, structNames, structMap)

    val outPort = flow.output
    val outSrc =
      if outPort.tpe == FormosaType.Unit then ""
      else
        flow.wires
          .collectFirst {
            case Wire(source, Endpoint.Out(p)) if p == outPort.name =>
              renderEndpointSource(source, Some(outPort.tpe), flowInputTypes, blockDefs, allFlows, structMap)
          }
          .getOrElse("0")

    val output = SourceTemplateEngine.renderOutputStatement(outPort, outSrc, structMap)

    SourceTemplateEngine.renderMain(includeTypes, expectedArgc, externs, usageArgs, inputDecls, calls, output)

  /** Generates a C function implementing a non-Main flow. */
  private def generateFlowC(
      flow: NormalizedFlow,
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, NormalizedFlow],
      structNames: Set[String],
      structMap: Map[String, StructDef],
      includeTypes: String
  ): String =
    val cName = CGenerationPrompt.sanitizeName(flow.name)
    val returnType = mapType(flow.output.tpe)
    val params = SourceTemplateEngine.getFlowParams(structNames, flow)
    val invocations = topologicalOrder(flow)
    val externs = SourceTemplateEngine.externDecls(invocations.map(_.callee).distinct, blockDefs, allFlows, structNames)
    val flowInputTypes = flow.inputs.map(port => port.name -> port.tpe).toMap
    val calls = callSection(invocations, flow, blockDefs, allFlows, structNames, structMap)

    val returnSrc: Option[String] =
      if flow.output.tpe == FormosaType.Unit then None
      else
        flow.wires
          .collectFirst { case Wire(source, Endpoint.Out(_)) =>
            renderEndpointSource(source, Some(flow.output.tpe), flowInputTypes, blockDefs, allFlows, structMap)
          }
          .orElse(sys.error(s"Flow '${flow.name}' has no wire to OUT"))

    SourceTemplateEngine.renderFlow(includeTypes, cName, returnType, params, externs, calls, returnSrc)

  /** Generates the body call sequence for a flow in topological order. */
  private def callSection(
      invocations: List[InvocationRef],
      flow: NormalizedFlow,
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, NormalizedFlow],
      structNames: Set[String] = Set.empty,
      structMap: Map[String, StructDef] = Map.empty
  ): String =
    val flowInputTypes = flow.inputs.map(port => port.name -> port.tpe).toMap
    invocations
      .flatMap { invocation =>
        val name = invocation.callee
        val calleeOpt: Option[(List[lang.Port], FormosaType)] = blockDefs.get(name) match
          case Some(bd) => Some((bd.inputs, bd.output.tpe))
          case None     => allFlows.get(name).map(sf => (sf.inputs, sf.output.tpe))

        calleeOpt.map { case (calleeInputs, retTpe) =>
          val cName = CGenerationPrompt.sanitizeName(name)
          val retType = mapType(retTpe)
          val wireName = invocationWireName(invocation)
          val args = calleeInputs
            .map { port =>
              flow.wires
                .collectFirst {
                  case Wire(source, Endpoint.Block(`name`, p, callId))
                      if p == port.name && InvocationRef(name, callId) == invocation =>
                    renderEndpointSource(source, Some(port.tpe), flowInputTypes, blockDefs, allFlows, structMap)
                }
                .getOrElse(s"/* unresolved: $name.${port.name} */ 0")
            }
            .mkString(", ")
          SourceTemplateEngine.renderCallAssignment(retType, wireName, cName, args)
        }
      }
      .mkString("\n")

  private def topologicalOrder(flow: NormalizedFlow): List[InvocationRef] =
    val all = NormalizedFlow.getInvocations(flow)

    val deps: Map[InvocationRef, Set[InvocationRef]] = all.map { invocation =>
      invocation -> flow.wires
        .collect {
          case Wire(source, Endpoint.Block(dst, _, dstCallId)) if InvocationRef(dst, dstCallId) == invocation =>
            endpointInvocations(source)
        }
        .flatten
        .toSet
    }.toMap

    val scheduled = ListBuffer.empty[InvocationRef]
    val remaining = mutable.LinkedHashSet.from(all)

    while remaining.nonEmpty do
      val ready = remaining.filter(b => deps(b).forall(scheduled.contains))
      if ready.isEmpty then sys.error(s"Cycle detected in flow '${flow.name}'")
      val next = ready.toList.minBy(ref => ref.callId.map(_.value).getOrElse(ref.callee))
      scheduled += next
      remaining -= next

    scheduled.toList
