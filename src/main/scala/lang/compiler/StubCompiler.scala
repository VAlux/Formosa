package lang.compiler

import lang.BlockDef
import prompt.CGenerationPrompt

import scala.concurrent.{ExecutionContext, Future}

/** Trivial compiler for tests: returns a naive C function without calling the LLM. */
object StubCompiler extends Compiler:

  def generateC(block: BlockDef, buildDir: Option[java.nio.file.Path] = None)(using ExecutionContext): Future[String] =
    val cName   = CGenerationPrompt.sanitizeName(block.name)
    val params  = block.inputs.map(p => s"${cType(p.tpe)} ${p.name}").mkString(", ")
    val retType = cType(block.output.tpe)
    val body =
      if block.inputs.size == 2
        && block.inputs.forall(p => p.tpe == "i32" || p.tpe == "int")
        && (block.output.tpe == "i32" || block.output.tpe == "int")
      then s"return ${block.inputs.head.name} + ${block.inputs(1).name};"
      else block.inputs.headOption
        .map(p => s"return ${p.name};")
        .getOrElse("return 0;")

    Future.successful(s"$retType $cName($params) {\n  $body\n}")

  private def cType(tpe: String): String = tpe match
    case "i32" | "int"    => "int32_t"
    case "i64" | "long"   => "int64_t"
    case "f32" | "float"  => "float"
    case "f64" | "double" => "double"
    case other => throw new IllegalArgumentException(s"Unsupported type: $other")
