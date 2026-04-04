package lang.compiler

import http.{ChatMessage, CompletionClient}
import lang.{BlockDef, StructDef}
import lang.FormosaToCTypeMapping.*
import logging.Logger
import prompt.CGenerationPrompt

import java.nio.file.{Files, Path}
import scala.concurrent.{ExecutionContext, Future}

final class LLMCompiler(client: CompletionClient) extends Compiler:

  private val maxAttempts = 10

  def generate(
      block: BlockDef,
      structs: List[StructDef] = Nil,
      buildDir: Option[Path] = None
  )(using ExecutionContext): Future[String] =
    Future {
      val sys  = ChatMessage("system", CGenerationPrompt.renderSystem)
      val user = ChatMessage("user", CGenerationPrompt.renderUser(block, structs))
      retry(block, structs, messages = Seq(sys, user), attempt = 1, buildDir = buildDir)
    }

  private def retry(
      block: BlockDef,
      structs: List[StructDef],
      messages: Seq[ChatMessage],
      attempt: Int,
      buildDir: Option[Path]
  ): String =
    Logger.debug("llm", s"sending request for '${block.name}' (attempt $attempt/$maxAttempts)")
    val raw  = client.complete(messages, temperature = 0.2)
    val code = blockPreamble(block, structs) + sanitizeC(raw)

    Logger.debug("llm", s"received ${code.linesIterator.length} lines for '${block.name}':\n$code\n")
    Logger.debug("validate", s"compiling and running harness for '${block.name}'")

    val structMap = structs.map(s => s.name -> s).toMap
    val harness   = buildValidationHarness(block, code, structMap)
    val result    = ClangCompiler.compileAndRun(code, harness)

    if result.succeeded then
      buildDir.foreach { dir =>
        val artifact = dir.resolve(s"${block.name}_harness.c")
        Files.writeString(artifact, harness)
        Logger.debug("validate", s"harness written → $artifact")
      }
      Logger.info("validate", s"✓ all ${block.examples.size} example(s) passed for '${block.name}'")
      code
    else if attempt >= maxAttempts then
      sys.error(
        s"Block '${block.name}' failed validation after $maxAttempts attempts.\n" +
          s"stderr: ${result.stderr}\nstdout: ${result.stdout}"
      )
    else
      Logger.error("validate", s"✗ examples failed for '${block.name}' (attempt $attempt/$maxAttempts):")
      if result.stderr.nonEmpty then Logger.debug("validate", s"stderr: ${result.stderr}")
      if result.stdout.nonEmpty then Logger.debug("validate", s"stdout: ${result.stdout}")
      Logger.debug("llm", s"retrying '${block.name}'...")
      val failures = Seq(result.stderr, result.stdout).filter(_.nonEmpty).mkString("\n")
      val nextMessages = messages
        :+ ChatMessage("assistant", code)
        :+ ChatMessage("user", CGenerationPrompt.renderRetry(code, failures, structs))
      retry(block, structs, nextMessages, attempt + 1, buildDir)

  private def buildValidationHarness(
      block: BlockDef,
      _fnSource: String,
      structMap: Map[String, StructDef]
  ): String =
    val structNames = structMap.keySet
    val cName   = CGenerationPrompt.sanitizeName(block.name)
    val params  = block.inputs.map(p => s"${mapType(p.tpe, structNames)} ${p.name}").mkString(", ")
    val retType = mapType(block.output.tpe, structNames)
    val outTpe  = block.output.tpe
    val isStruct = structMap.contains(outTpe)
    val isString = outTpe == "string"

    val tests = block.examples.zipWithIndex
      .map { case (ex, i) =>
        val args = block.inputs
          .zip(ex.args.value)
          .map { case (port, v) => jsonToCLiteral(port.tpe, v, structMap) }
          .mkString(", ")

        if isStruct then
          val sd = structMap(outTpe)
          val expected = jsonToCLiteral(outTpe, ex.value, structMap)
          val fieldConds = sd.fields
            .map { f =>
              if f.tpe == "string" then s"""strcmp(got.${f.name}, exp.${f.name}) != 0"""
              else s"got.${f.name} != exp.${f.name}"
            }
            .mkString(" || ")
          val failPrintf = sd.fields
            .map(f => s"got.${f.name}")
            .mkString(", ")
          val failFmt = sd.fields
            .map(f => s"${f.name}=${getFormat(f.tpe)}")
            .mkString(", ")
          s"""|{
              |  $retType got = $cName($args);
              |  $retType exp = $expected;
              |  if ($fieldConds) {
              |    printf("FAIL example $i: got {$failFmt}\\n", $failPrintf);
              |    failed = 1;
              |  }
              |}
              """.stripMargin
        else
          val expected = jsonToCLiteral(outTpe, ex.value, structMap)
          val cond = if isString then s"strcmp(got, $expected) != 0" else s"got != $expected"
          val argsMsg    = args.replace("\"", "\\\"")
          val expectedMsg = expected.replace("\"", "\\\"")
          s"""|{
              |  $retType got = $cName($args);
              |  if ($cond) {
              |    printf("FAIL example $i: $cName($argsMsg) expected $expectedMsg got ${getFormat(outTpe)}\\n", got);
              |    failed = 1;
              |  }
              |}
              """.stripMargin
      }
      .mkString("\n")

    val decl = if block.examples.isEmpty then "" else "  int failed = 0;\n"

    val check =
      if block.examples.isEmpty then ""
      else "\n  if (failed) return 1;\n  printf(\"OK\");"

    val structTypedefs = CGenerationPrompt.renderStructTypedefs(structMap.values.toList.sortBy(_.name))
    val extraIncludes  = if isString || isStruct then "#include <string.h>" else ""
    s"""|#include <stdint.h>
        |#include <stdio.h>
        |$extraIncludes
        |
        |$structTypedefs$retType $cName($params);
        |
        |int main(void) {
        |  $decl$tests$check
        |  return 0;
        |}""".stripMargin

  private def blockPreamble(block: BlockDef, structs: List[StructDef]): String =
    val allTypes    = (block.inputs.map(_.tpe) :+ block.output.tpe).toSet
    val needsString = allTypes.contains("string") || structs.nonEmpty
    val stringInclude = if needsString then "#include <string.h>\n" else ""
    val structTypedefs = CGenerationPrompt.renderStructTypedefs(structs)
    s"#include <stdint.h>\n${stringInclude}${structTypedefs}"

  private def sanitizeC(s: String): String =
    s.replaceAll("(?s)```c\\s*", "")
      .replaceAll("(?s)```\\s*", "")
      .replaceAll("(?s)<think>.*?</think>", "")
      .trim

  private def escapeC(s: String): String =
    s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t")

  private def jsonToCLiteral(tpe: String, v: ujson.Value, structMap: Map[String, StructDef]): String = v match
    case ujson.Num(n) =>
      tpe match
        case "int" | "long" => n.toLong.toString
        case "float"        => s"${n}f"
        case _              => n.toString
    case ujson.Str(s) => s""""${escapeC(s)}""""
    case ujson.True   => "1"
    case ujson.False  => "0"
    case ujson.Obj(fields) =>
      structMap.get(tpe) match
        case Some(sd) =>
          val inits = sd.fields
            .map { f => s".${f.name} = ${jsonToCLiteral(f.tpe, fields(f.name), structMap)}" }
            .mkString(", ")
          s"($tpe){$inits}"
        case None =>
          throw new IllegalArgumentException(s"Received JSON object for non-struct type '$tpe'")
    case other => throw new IllegalArgumentException(s"Unsupported example value: $other")
