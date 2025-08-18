package lang.compiler

import lang.BlockDef

object LLMCompiler extends Compiler:
  import scala.concurrent.Future

  override def generateWAT(block: BlockDef): Future[String] =
    ???
