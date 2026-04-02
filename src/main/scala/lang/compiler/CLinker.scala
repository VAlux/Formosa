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
      outputDir: Path,
      binaryName: String
  ): CompileResult =
    Files.createDirectories(outputDir)
    val mainC = generateMainC(flow, blockDefs)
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

  private def generateMainC(flow: Flow, blockDefs: Map[String, BlockDef]): String =
    val blockNames  = topologicalOrder(flow)
    val inputCount  = flow.inputs.size
    val expectedArgc = inputCount + 1 // argv[0] is the binary name

    // extern declarations for each block function
    val externs = blockNames
      .flatMap { name =>
        blockDefs.get(name).map { bd =>
          val params  = bd.inputs.map(p => s"${cType(bd, p.tpe)} ${p.name}").mkString(", ")
          val retType = cType(bd, bd.output.tpe)
          val cName   = CGenerationPrompt.sanitizeName(name)
          s"extern $retType $cName($params);"
        }
      }
      .mkString("\n")

    // usage hint listing each input port and its type
    val usageArgs = flow.inputs.map(p => s"<${p.name}:${cType(null, p.tpe)}>").mkString(" ")

    // parse each flow input from argv
    val inputDecls = flow.inputs.zipWithIndex
      .map { case (port, i) =>
        val t      = cType(null, port.tpe)
        val parser = argvParser(port.tpe, i + 1)
        s"  $t in_${port.name} = $parser;"
      }
      .mkString("\n")

    // calls in topological order
    val calls = blockNames
      .flatMap { name =>
        blockDefs.get(name).map { bd =>
          val cName   = CGenerationPrompt.sanitizeName(name)
          val retType = cType(bd, bd.output.tpe)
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
        |#include <stdlib.h>
        |
        |$externs
        |
        |int main(int argc, char** argv) {
        |  if (argc != $expectedArgc) {
        |    fprintf(stderr, "Usage: %s $usageArgs\\n", argv[0]);
        |    return 1;
        |  }
        |$inputDecls
        |$calls
        |$outputs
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

  private def argvParser(tpe: String, idx: Int): String = tpe match
    case "i32" | "int"    => s"(int32_t)atoi(argv[$idx])"
    case "i64" | "long"   => s"(int64_t)atoll(argv[$idx])"
    case "f32" | "float"  => s"(float)atof(argv[$idx])"
    case "f64" | "double" => s"(double)atof(argv[$idx])"
    case other            => throw new IllegalArgumentException(s"Unsupported type: $other")
