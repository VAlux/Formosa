package lang.compiler

import lang.BlockDef

import java.nio.file.Path
import scala.concurrent.{ExecutionContext, Future}

trait Compiler:
  def generate(block: BlockDef, buildDir: Option[Path] = None)(using ExecutionContext): Future[String]
