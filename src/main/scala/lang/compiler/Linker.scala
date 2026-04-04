package lang.compiler

import lang.*
import lang.FormosaToCTypeMapping.*
import lang.compiler.ClangCompiler.CompileResult
import lang.ir.IRTemplateEngine
import prompt.CGenerationPrompt

import java.nio.file.{Files, Path}
import scala.collection.mutable
import scala.collection.mutable.ListBuffer
import scala.sys.process.*

case class LinkerContext(
    flow: Flow,
    blockDefs: Map[String, BlockDef],
    blockSources: Map[String, String],
    allFlows: Map[String, Flow],
    structs: List[StructDef] = Nil,
    outputDir: Path,
    binaryName: String
)

/** Links all crystallized block C sources for a program into a single native binary.
  *
  * Generates a `main.c` for the Main flow and one `.c` function file per non-Main sub-flow, then compiles everything
  * with clang. Non-Main flows are emitted as plain C functions callable from the Main flow or other sub-flows.
  */
class Linker(clangPath: String = "clang"):
  def link(context: LinkerContext): CompileResult =
    Files.createDirectories(context.outputDir)

    val structNames = context.structs.map(_.name).toSet
    val structMap = context.structs.map(s => s.name -> s).toMap

    // Validate Main flow has no struct-typed inputs (no CLI JSON parsing).
    context.flow.inputs.foreach { p =>
      if structNames.contains(p.tpe) then
        sys.error(
          s"Main flow input '${p.name}' has struct type '${p.tpe}'. " +
            "Struct-typed inputs are not supported for the Main flow."
        )
    }

    // Write shared types header if there are any structs.
    val typesHeader = context.outputDir.resolve("types.h")
    Files.writeString(typesHeader, IRTemplateEngine.renderTypesHeader(context.structs))

    val includeTypes = if context.structs.nonEmpty then "#include \"types.h\"\n" else ""

    val flowFiles = context.allFlows.map { case (name, subFlow) =>
      val src = generateFlowC(subFlow, context.blockDefs, context.allFlows, structNames, includeTypes)
      val f = context.outputDir.resolve(s"${CGenerationPrompt.sanitizeName(name)}_flow.c")
      Files.writeString(f, src)
      f
    }.toSeq

    val mainC = generateMainC(context.flow, context.blockDefs, context.allFlows, structNames, structMap, includeTypes)
    val mainFile = context.outputDir.resolve(s"${context.binaryName}_main.c")
    Files.writeString(mainFile, mainC)

    // Write block source files. When structs are present, strip the inline typedef text that was
    // embedded during validation (so it does not conflict with the shared types.h) and replace the
    // stdint.h include with types.h (which itself includes stdint.h).
    val inlineTypedefs = IRTemplateEngine.renderStructTypedefs(context.structs)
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
    val allSources = blockFiles.map(_.toString) ++ flowFiles.map(_.toString) :+ mainFile.toString

    val stdout = new StringBuilder
    val stderr = new StringBuilder
    val logger = ProcessLogger(out => stdout.append(out).append("\n"), err => stderr.append(err).append("\n"))

    val exitCode =
      try Process(Seq(clangPath, "-std=c23") ++ allSources ++ Seq("-o", binFile.toString)).!(logger)
      catch
        case _: java.io.IOException =>
          return CompileResult(
            127,
            "",
            s"clang not found at '$clangPath'. Install Clang or set clang-path in .formosa/config.yaml"
          )

    CompileResult(exitCode, stdout.toString.trim, stderr.toString.trim)

  private def generateMainC(
      flow: Flow,
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, Flow],
      structNames: Set[String],
      structMap: Map[String, StructDef],
      includeTypes: String
  ): String =
    val calleeNames = topologicalOrder(flow, blockDefs, allFlows)
    val inputCount = flow.inputs.size
    val expectedArgc = inputCount + 1

    val externs = externDecls(calleeNames, blockDefs, allFlows, structNames)
    val usageArgs = flow.inputs.map(p => s"<${p.name}:${mapType(p.tpe, structNames)}>").mkString(" ")

    val inputDecls = flow.inputs.zipWithIndex
      .map { case (port, i) =>
        s"  ${mapType(port.tpe, structNames)} in_${port.name} = ${parseArgument(port.tpe, i + 1)};"
      }
      .mkString("\n")

    val calls = callSection(calleeNames, flow, blockDefs, allFlows, structNames)

    val outPort = flow.output
    val outSrc = flow.wires
      .collectFirst {
        case Wire(Endpoint.Block(srcBlock, _), Endpoint.Out(p)) if p == outPort.name =>
          s"wire_${CGenerationPrompt.sanitizeName(srcBlock)}"
        case Wire(Endpoint.In(fromPort), Endpoint.Out(p)) if p == outPort.name =>
          s"in_$fromPort"
      }
      .getOrElse("0")

    val output = structMap.get(outPort.tpe) match
      case Some(sd) =>
        val fmt = sd.fields.map(f => s""""${f.name}": ${getFormat(f.tpe)}""").mkString(", ")
        val args = sd.fields.map(f => s"$outSrc.${f.name}").mkString(", ")
        s"""printf("{$fmt}\\n", $args);"""
      case None =>
        s"""printf("${outPort.name} = ${getFormat(outPort.tpe)}\\n", $outSrc);"""

    IRTemplateEngine.renderMain(includeTypes, expectedArgc, externs, usageArgs, inputDecls, calls, output)

  /** Generates a C function implementing a non-Main flow. */
  private def generateFlowC(
      flow: Flow,
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, Flow],
      structNames: Set[String],
      includeTypes: String
  ): String =
    val cName = CGenerationPrompt.sanitizeName(flow.name)
    val retType = mapType(flow.output.tpe, structNames)
    val params = flow.inputs.map(p => s"${mapType(p.tpe, structNames)} in_${p.name}").mkString(", ")
    val calleeNames = topologicalOrder(flow, blockDefs, allFlows)
    val externs = externDecls(calleeNames, blockDefs, allFlows, structNames)
    val calls = callSection(calleeNames, flow, blockDefs, allFlows, structNames)

    val returnSrc = flow.wires
      .collectFirst {
        case Wire(Endpoint.Block(src, _), Endpoint.Out(_)) => s"wire_${CGenerationPrompt.sanitizeName(src)}"
        case Wire(Endpoint.In(port), Endpoint.Out(_))      => s"in_$port"
      }
      .getOrElse(sys.error(s"Flow '${flow.name}' has no wire to OUT"))

    IRTemplateEngine.renderFlow(includeTypes, cName, retType, params, externs, calls, returnSrc)

  /** Produces `extern` forward declarations for a list of callee names (blocks and sub-flows). */
  private def externDecls(
      calleeNames: List[String],
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, Flow],
      structNames: Set[String] = Set.empty
  ): String =
    calleeNames
      .flatMap { name =>
        blockDefs
          .get(name)
          .map { bd =>
            val params = getParams(bd, structNames)
            val retType = mapType(bd.output.tpe, structNames)
            s"extern $retType ${CGenerationPrompt.sanitizeName(name)}($params);"
          }
          .orElse(allFlows.get(name).map { subFlow =>
            val params = subFlow.inputs.map(p => s"${mapType(p.tpe, structNames)} in_${p.name}").mkString(", ")
            val retType = mapType(subFlow.output.tpe, structNames)
            s"extern $retType ${CGenerationPrompt.sanitizeName(name)}($params);"
          })
      }
      .mkString("\n")

  def getParams(bd: BlockDef, structNames: Set[String] = Set.empty): String =
    bd.inputs.map(p => s"${mapType(p.tpe, structNames)} ${p.name}").mkString(", ")

  /** Generates the body call sequence for a flow in topological order. */
  private def callSection(
      calleeNames: List[String],
      flow: Flow,
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, Flow],
      structNames: Set[String] = Set.empty
  ): String =
    calleeNames
      .flatMap { name =>
        val calleeOpt: Option[(List[lang.Port], String)] = blockDefs.get(name) match
          case Some(bd) => Some((bd.inputs, bd.output.tpe))
          case None     => allFlows.get(name).map(sf => (sf.inputs, sf.output.tpe))

        calleeOpt.map { case (calleeInputs, retTpe) =>
          val cName = CGenerationPrompt.sanitizeName(name)
          val retType = mapType(retTpe, structNames)
          val args = calleeInputs
            .map { port =>
              flow.wires
                .collectFirst {
                  case Wire(Endpoint.In(fromPort), Endpoint.Block(`name`, p)) if p == port.name =>
                    s"in_$fromPort"
                  case Wire(Endpoint.Block(srcBlock, _), Endpoint.Block(`name`, p)) if p == port.name =>
                    s"wire_${CGenerationPrompt.sanitizeName(srcBlock)}"
                }
                .getOrElse(s"/* unresolved: $name.${port.name} */ 0")
            }
            .mkString(", ")
          s"$retType wire_$cName = $cName($args);"
        }
      }
      .mkString("\n")

  private def topologicalOrder(
      flow: Flow,
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, Flow]
  ): List[String] =
    val all = Flow.getCalleeNames(flow).toList

    val deps: Map[String, Set[String]] = all.map { name =>
      val needed = flow.wires.collect {
        case Wire(Endpoint.Block(src, _), Endpoint.Block(dst, _)) if dst == name => src
      }.toSet
      name -> needed
    }.toMap

    val scheduled = ListBuffer.empty[String]
    val remaining = mutable.LinkedHashSet.from(all)

    while remaining.nonEmpty do
      val ready = remaining.filter(b => deps(b).forall(scheduled.contains))
      if ready.isEmpty then sys.error(s"Cycle detected in flow '${flow.name}'")
      val next = ready.toList.min
      scheduled += next
      remaining -= next

    scheduled.toList
