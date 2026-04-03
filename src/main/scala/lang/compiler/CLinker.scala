package lang.compiler

import lang.compiler.ClangCompiler.CompileResult
import lang.{BlockDef, Endpoint, Flow, Wire}
import prompt.CGenerationPrompt

import java.nio.file.{Files, Path}
import scala.sys.process.*

/** Links all crystallized block C sources for a program into a single native binary.
  *
  * Generates a `main.c` for the Main flow and one `.c` function file per non-Main sub-flow, then compiles everything
  * with clang. Non-Main flows are emitted as plain C functions callable from the Main flow or other sub-flows.
  */
class CLinker(clangPath: String = "clang"):

  def link(
      flow: Flow,
      blockDefs: Map[String, BlockDef],
      blockSources: Map[String, String],
      allFlows: Map[String, Flow],
      outputDir: Path,
      binaryName: String
  ): CompileResult =
    Files.createDirectories(outputDir)

    val flowFiles = allFlows.map { case (name, subFlow) =>
      val src = generateFlowC(subFlow, blockDefs, allFlows)
      val f = outputDir.resolve(s"${CGenerationPrompt.sanitizeName(name)}_flow.c")
      Files.writeString(f, src)
      f
    }.toSeq

    val mainC = generateMainC(flow, blockDefs, allFlows)
    val mainFile = outputDir.resolve(s"${binaryName}_main.c")
    Files.writeString(mainFile, mainC)

    val blockFiles = blockSources.map { case (name, src) =>
      val f = outputDir.resolve(s"${CGenerationPrompt.sanitizeName(name)}.c")
      Files.writeString(f, src)
      f
    }.toSeq

    val binFile = outputDir.resolve(binaryName)
    val allSources = blockFiles.map(_.toString) ++ flowFiles.map(_.toString) :+ mainFile.toString

    val stdout = new StringBuilder
    val stderr = new StringBuilder
    val logger = ProcessLogger(out => stdout.append(out).append("\n"), err => stderr.append(err).append("\n"))

    val exitCode =
      try Process(Seq(clangPath) ++ allSources ++ Seq("-o", binFile.toString)).!(logger)
      catch
        case _: java.io.IOException =>
          return CompileResult(
            127,
            "",
            s"clang not found at '$clangPath'. Install Clang or set clang-path in .formosa/config.yaml"
          )

    CompileResult(exitCode, stdout.toString.trim, stderr.toString.trim)

  private def generateMainC(flow: Flow, blockDefs: Map[String, BlockDef], allFlows: Map[String, Flow]): String =
    val calleeNames = topologicalOrder(flow, blockDefs, allFlows)
    val inputCount = flow.inputs.size
    val expectedArgc = inputCount + 1 // argv[0] is the binary name

    val externs = externDecls(calleeNames, blockDefs, allFlows)

    val usageArgs = flow.inputs.map(p => s"<${p.name}:${cType(p.tpe)}>").mkString(" ")

    val inputDecls = flow.inputs.zipWithIndex
      .map { case (port, i) =>
        s"  ${cType(port.tpe)} in_${port.name} = ${argvParser(port.tpe, i + 1)};"
      }
      .mkString("\n")

    val calls = callSection(calleeNames, flow, blockDefs, allFlows)

    val outPort = flow.output
    val outSrc = flow.wires
      .collectFirst {
        case Wire(Endpoint.Block(srcBlock, _), Endpoint.Out(p)) if p == outPort.name =>
          s"wire_${CGenerationPrompt.sanitizeName(srcBlock)}"
        case Wire(Endpoint.In(fromPort), Endpoint.Out(p)) if p == outPort.name =>
          s"in_$fromPort"
      }
      .getOrElse("0")

    val output = s"""  printf("${outPort.name} = ${printfFmt(outPort.tpe)}\\n", $outSrc);"""

    s"""|#include <stdint.h>
        |#include <stdio.h>
        |#include <stdlib.h>
        |#include <string.h>
        |
        |$externs
        |
        |int main(int argc, char** argv) {
        |  if (argc != $expectedArgc) {
        |    fprintf(stderr, "Usage: %s $usageArgs\\n", argv[0]);
        |    return 1;
        |  }
        |  
        |  $inputDecls
        |  $calls
        |  $output
        |  
        |  return 0;
        |}""".stripMargin

  /** Generates a C function implementing a non-Main flow. */
  private def generateFlowC(flow: Flow, blockDefs: Map[String, BlockDef], allFlows: Map[String, Flow]): String =
    val cName = CGenerationPrompt.sanitizeName(flow.name)
    val retType = cType(flow.output.tpe)
    val params = flow.inputs.map(p => s"${cType(p.tpe)} in_${p.name}").mkString(", ")
    val calleeNames = topologicalOrder(flow, blockDefs, allFlows)
    val externs = externDecls(calleeNames, blockDefs, allFlows)
    val calls = callSection(calleeNames, flow, blockDefs, allFlows)

    val returnSrc = flow.wires
      .collectFirst {
        case Wire(Endpoint.Block(src, _), Endpoint.Out(_)) => s"wire_${CGenerationPrompt.sanitizeName(src)}"
        case Wire(Endpoint.In(p), Endpoint.Out(_))         => s"in_$p"
      }
      .getOrElse(sys.error(s"Flow '${flow.name}' has no wire to OUT"))

    s"""|#include <stdint.h>
        |#include <string.h>
        |
        |$externs
        |
        |$retType $cName($params) {
        |$calls
        |  return $returnSrc;
        |}""".stripMargin

  /** Produces `extern` forward declarations for a list of callee names (blocks and sub-flows). */
  private def externDecls(
      calleeNames: List[String],
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, Flow]
  ): String =
    calleeNames
      .flatMap { name =>
        blockDefs
          .get(name)
          .map { bd =>
            val params = bd.inputs.map(p => s"${cType(p.tpe)} ${p.name}").mkString(", ")
            val retType = cType(bd.output.tpe)
            s"extern $retType ${CGenerationPrompt.sanitizeName(name)}($params);"
          }
          .orElse(allFlows.get(name).map { sf =>
            val params = sf.inputs.map(p => s"${cType(p.tpe)} in_${p.name}").mkString(", ")
            val retType = cType(sf.output.tpe)
            s"extern $retType ${CGenerationPrompt.sanitizeName(name)}($params);"
          })
      }
      .mkString("\n")

  /** Generates the body call sequence for a flow in topological order. */
  private def callSection(
      calleeNames: List[String],
      flow: Flow,
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, Flow]
  ): String =
    calleeNames
      .flatMap { name =>
        val calleeOpt: Option[(List[lang.Port], String)] = blockDefs.get(name) match
          case Some(bd) => Some((bd.inputs, bd.output.tpe))
          case None     => allFlows.get(name).map(sf => (sf.inputs, sf.output.tpe))

        calleeOpt.map { case (calleeInputs, retTpe) =>
          val cName = CGenerationPrompt.sanitizeName(name)
          val retType = cType(retTpe)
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
          s"  $retType wire_$cName = $cName($args);"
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

    val scheduled = scala.collection.mutable.ListBuffer.empty[String]
    val remaining = scala.collection.mutable.LinkedHashSet.from(all)

    while remaining.nonEmpty do
      val ready = remaining.filter(b => deps(b).forall(scheduled.contains))
      if ready.isEmpty then sys.error(s"Cycle detected in flow '${flow.name}'")
      val next = ready.toList.min
      scheduled += next
      remaining -= next

    scheduled.toList

  private def cType(tpe: String): String = tpe match
    case "i32" | "int"    => "int32_t"
    case "i64" | "long"   => "int64_t"
    case "f32" | "float"  => "float"
    case "f64" | "double" => "double"
    case "string" | "str" => "const char*"
    case other            => throw new IllegalArgumentException(s"Unsupported type: $other")

  private def printfFmt(tpe: String): String = tpe match
    case "i32" | "int"    => "%d"
    case "i64" | "long"   => "%ld"
    case "f32" | "float"  => "%f"
    case "f64" | "double" => "%lf"
    case "string" | "str" => "%s"
    case _                => "%d"

  private def argvParser(tpe: String, idx: Int): String = tpe match
    case "i32" | "int"    => s"(int32_t)atoi(argv[$idx])"
    case "i64" | "long"   => s"(int64_t)atoll(argv[$idx])"
    case "f32" | "float"  => s"(float)atof(argv[$idx])"
    case "f64" | "double" => s"(double)atof(argv[$idx])"
    case "string" | "str" => s"argv[$idx]"
    case other            => throw new IllegalArgumentException(s"Unsupported type: $other")
