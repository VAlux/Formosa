package lang.compiler

import lang.{Block, BlockDef, BlockState}

import java.nio.file.{Files, Path}
import scala.concurrent.{ExecutionContext, Future}

object Crystalliser:
  def crystallise(
    blockDef: BlockDef,
    compiler: Compiler,
    buildDir: Option[Path] = None
  )(using ExecutionContext): Future[Block] =
    println(s"[crystallise] starting '${blockDef.name}' — ${blockDef.inputs.map(p => s"${p.name}:${p.tpe}").mkString(", ")} → ${blockDef.output.tpe} (${blockDef.examples.size} example(s))")
    compiler.generateC(blockDef, buildDir).map { cSource =>
      buildDir.foreach { dir =>
        Files.createDirectories(dir)
        val artifact = dir.resolve(s"${blockDef.name}.c")
        Files.writeString(artifact, cSource)
        println(s"[crystallise] artifact written → $artifact")
      }
      println(s"[crystallise] '${blockDef.name}' crystallized (${cSource.linesIterator.length} lines of C)")
      Block(blockDef.copy(state = BlockState.Crystallized), cSource = cSource)
    }
