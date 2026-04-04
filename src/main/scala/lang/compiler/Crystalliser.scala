package lang.compiler

import lang.{Block, BlockDef, BlockState, StructDef}
import logging.Logger

import java.nio.file.{Files, Path}
import scala.concurrent.{ExecutionContext, Future}

object Crystalliser:

  def crystallise(
      blockDef: BlockDef,
      compiler: Compiler,
      buildDir: Option[Path] = None,
      structs: List[StructDef] = Nil
  )(using ExecutionContext): Future[Block] =
    val signature = blockDef.inputs.map(port => s"${port.name}:${port.tpe}").mkString(", ")

    Logger.info(
      "crystallise",
      s"starting '${blockDef.name}' — [$signature]-> ${blockDef.output.tpe} (${blockDef.examples.size} example(s))"
    )

    compiler
      .generate(blockDef, structs, buildDir)
      .map: cSource =>
        buildDir.foreach: dir =>
          Files.createDirectories(dir)
          val artifact = dir.resolve(s"${blockDef.name}.c")
          Files.writeString(artifact, cSource)
          Logger.debug("crystallise", s"artifact written ->  $artifact")

        Logger.info("crystallise", s"'${blockDef.name}' crystallized (${cSource.linesIterator.length} lines of C)")
        Block(blockDef.copy(state = BlockState.Crystallized), cSource = cSource)
