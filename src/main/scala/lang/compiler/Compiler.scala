package lang.compiler

import lang.Result
import lang.model.BlockDef
import lang.model.flow.Flow.StructDef

import java.nio.file.Path
import scala.concurrent.{ExecutionContext, Future}

trait Compiler:
  def generate(block: BlockDef, structs: List[StructDef] = Nil, buildDir: Option[Path] = None)(using
      ExecutionContext
  ): Future[Result[String]]
