package lang.compiler

import lang.BlockDef

import scala.concurrent.ExecutionContext

object StubCompiler extends Compiler:
  import scala.concurrent.Future

  override def generateWAT(block: BlockDef)(using ExecutionContext): Future[String] =
    // Very naive adder if there are exactly two i32 inputs.
    val fnBody =
      if block.inputs.size == 2
        && block.inputs.forall(_.tpe == "i32")
        && block.output.tpe == "i32"
      then "(i32.add (local.get 0) (local.get 1))"
      else "(local.get 0)"

    val params = block.inputs.map(_ => "(param i32)").mkString(" ")

    val results = s"(result ${block.output.tpe})"

    val locals = "" // no locals

    val wat =
      s"""
         |(module
         |  (func (export "run") $params $results
         |    $locals
         |    $fnBody
         |  )
         |)
         |""".stripMargin

    Future.successful(wat.trim)

  override def generateJsonAST(block: BlockDef)(using ExecutionContext): Future[String] = ???
