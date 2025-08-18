package lang.compiler

import lang.BlockDef

import scala.concurrent.Future


trait Compiler:
  def generateWAT(block: BlockDef): Future[String]