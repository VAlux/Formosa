package lang.compiler

import lang.compiler.ClangCompiler.CompileResult
import lang.{BlockDef, Endpoint, Flow, Wire}
import prompt.CGenerationPrompt

import java.nio.file.{Files, Path}
import scala.sys.process.*

/** Links all crystallized block C sources for a program into a single native binary.
  *
  * Generates a `main.c` that wires blocks together following the flow's DAG topology, then compiles everything with
  * clang.
  */
class CLinker(clangPath: String = "clang"):

  def link(
      flow: Flow,
      blockDefs: Map[String, BlockDef],
      blockSources: Map[String, String],
      flowInputs: Map[String, String],
      outputDir: Path,
      binaryName: String
  ): CompileResult =
    Files.createDirectories(outputDir)
    val mainC = generateMainC(flow, blockDefs, flowInputs)
    val mainFile = outputDir.resolve(s"${binaryName}_main.c")
    Files.writeString(mainFile, mainC)

    val blockFiles = blockSources.map { case (name, src) =>
      val f = outputDir.resolve(s"${CGenerationPrompt.sanitizeName(name)}.c")
      Files.writeString(f, src)
      f
    }.toSeq

    val binFile = outputDir.resolve(binaryName)
    val allSources = blockFiles.map(_.toString) :+ mainFile.toString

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

  private def generateMainC(
      flow: Flow,
      blockDefs: Map[String, BlockDef],
      flowInputs: Map[String, String]
  ): String =
    val blockNames = topologicalOrder(flow)

    // extern declarations for each block function
    val externs = blockNames
      .flatMap { name =>
        blockDefs.get(name).map { bd =>
          val params = bd.inputs.map(p => s"${cType(bd, p.tpe)} ${p.name}").mkString(", ")
          val retType = cType(bd, bd.output.tpe)
          val cName = CGenerationPrompt.sanitizeName(name)
          s"extern $retType $cName($params);"
        }
      }
      .mkString("\n")

    // flow input declarations with hard-coded values
    val inputDecls = flow.inputs
      .map { port =>
        val t = cType(null, port.tpe)
        val v = flowInputs.getOrElse(port.name, "0")
        val fmt = formatLiteral(port.tpe, v)
        s"  $t in_${port.name} = $fmt;"
      }
      .mkString("\n")

    // calls in topological order
    val calls = blockNames
      .flatMap { name =>
        blockDefs.get(name).map { bd =>
          val cName = CGenerationPrompt.sanitizeName(name)
          val retType = cType(bd, bd.output.tpe)
          // resolve each input port: find the wire whose target is this block port
          val args = bd.inputs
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

    // printf each flow output
    val outputs = flow.outputs
      .map { port =>
        val src = flow.wires
          .collectFirst {
            case Wire(Endpoint.Block(srcBlock, _), Endpoint.Out(p)) if p == port.name =>
              s"wire_${CGenerationPrompt.sanitizeName(srcBlock)}"
            case Wire(Endpoint.In(fromPort), Endpoint.Out(p)) if p == port.name =>
              s"in_$fromPort"
          }
          .getOrElse("0")
        val fmt = printfFmt(port.tpe)
        s"""  printf("${port.name} = $fmt\\n", $src);"""
      }
      .mkString("\n")

    s"""|#include <stdint.h>
        |#include <stdio.h>
        |
        |$externs
        |
        |int main(void) {
        |  $inputDecls
        |  $calls
        |  $outputs
        |  return 0;
        |}""".stripMargin

  private def topologicalOrder(flow: Flow): List[String] =
    val all = Flow.getBlockNames(flow).toList.sorted

    // deps(block) = set of blocks whose output this block depends on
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
      val next = ready.min
      scheduled += next
      remaining -= next

    scheduled.toList

  private def cType(bd: BlockDef | Null, tpe: String): String = tpe match
    case "i32" | "int"    => "int32_t"
    case "i64" | "long"   => "int64_t"
    case "f32" | "float"  => "float"
    case "f64" | "double" => "double"
    case other            => throw new IllegalArgumentException(s"Unsupported type: $other")

  private def printfFmt(tpe: String): String = tpe match
    case "i32" | "int"    => "%d"
    case "i64" | "long"   => "%ld"
    case "f32" | "float"  => "%f"
    case "f64" | "double" => "%lf"
    case _                => "%d"

  private def formatLiteral(tpe: String, v: String): String = tpe match
    case "f32" | "float" => if v.contains('.') then s"${v}f" else s"${v}.0f"
    case _               => v
