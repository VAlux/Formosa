package lang.compiler

import lang.BlockDef

import scala.concurrent.{ExecutionContext, Future}

trait Compiler:
  def generateJsonAST(block: BlockDef)(using ExecutionContext): Future[String]
  def generateWAT(block: BlockDef)(using ExecutionContext): Future[String]
