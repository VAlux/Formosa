package lang.compiler

import http.{ChatMessage, CompletionClient}
import lang.BlockDef
import logging.Logger
import prompt.CGenerationPrompt

import java.nio.file.{Files, Path}
import scala.concurrent.{ExecutionContext, Future}

final class LLMCompiler(client: CompletionClient) extends Compiler:

  private val maxAttempts = 3

  def generateC(block: BlockDef, buildDir: Option[Path] = None)(using ExecutionContext): Future[String] =
    Future {
      val sys  = ChatMessage("system", CGenerationPrompt.renderSystem)
      val user = ChatMessage("user", CGenerationPrompt.renderUser(block))
      retry(block, messages = Seq(sys, user), attempt = 1, buildDir = buildDir)
    }

  private def retry(block: BlockDef, messages: Seq[ChatMessage], attempt: Int, buildDir: Option[Path]): String =
    Logger.debug("llm", s"sending request for '${block.name}' (attempt $attempt/$maxAttempts)")
    val raw  = client.complete(messages, temperature = 0.2)
    val code = blockPreamble(block) + sanitizeC(raw)
    Logger.debug("llm", s"received ${code.linesIterator.length} lines for '${block.name}':\n$code\n")

    Logger.debug("validate", s"compiling and running harness for '${block.name}'")
    val harness = buildValidationHarness(block, code)
    val result  = ClangCompiler.compileAndRun(code, harness)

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
      val failures     = Seq(result.stderr, result.stdout).filter(_.nonEmpty).mkString("\n")
      val nextMessages = messages
        :+ ChatMessage("assistant", code)
        :+ ChatMessage("user", CGenerationPrompt.renderRetry(code, failures))
      retry(block, nextMessages, attempt + 1, buildDir)

  private def buildValidationHarness(block: BlockDef, _fnSource: String): String =
    val cName = CGenerationPrompt.sanitizeName(block.name)
    val params = block.inputs.map(p => s"${cType(p.tpe)} ${p.name}").mkString(", ")
    val retType = cType(block.output.tpe)
    val retFmt = formatSpec(block.output.tpe)

    val tests = block.examples.zipWithIndex
      .map { case (ex, i) =>
        val args = block.inputs
          .zip(ex.args.value)
          .map { case (port, v) =>
            jsonToCLiteral(port.tpe, v)
          }
          .mkString(", ")
        val expected = jsonToCLiteral(block.output.tpe, ex.value)
        val isString = block.output.tpe == "string" || block.output.tpe == "str"
        val cond = if isString then s"strcmp(got, $expected) != 0" else s"got != $expected"
        val argsMsg    = args.replace("\"", "\\\"")
        val expectedMsg = expected.replace("\"", "\\\"")
        s"""|{
            |  $retType got = $cName($args);
            |  if ($cond) {
            |    printf("FAIL example $i: $cName($argsMsg) expected $expectedMsg got $retFmt\\n", got);
            |    failed = 1;
            |  }
            |}
            """.stripMargin
      }
      .mkString("\n")

    val decl = if block.examples.isEmpty then "" else s"  int failed = 0;\n"
    val check = if block.examples.isEmpty then "" else s"\n  if (failed) return 1;\n  printf(\"OK\\n\");"

    val extraIncludes = if retType == "const char*" then "\n#include <string.h>" else ""
    s"""|#include <stdint.h>
        |#include <stdio.h>$extraIncludes
        |
        |$retType $cName($params);
        |
        |int main(void) {
        |  $decl$tests$check
        |  return 0;
        |}""".stripMargin

  private def blockPreamble(block: BlockDef): String =
    val allTypes = (block.inputs.map(_.tpe) :+ block.output.tpe).toSet
    val needsString = allTypes.exists(t => t == "string" || t == "str")
    val stringInclude = if needsString then "#include <string.h>\n" else ""
    s"#include <stdint.h>\n${stringInclude}"

  private def sanitizeC(s: String): String =
    s.replaceAll("(?s)```c\\s*", "")
      .replaceAll("(?s)```\\s*", "")
      .replaceAll("(?s)<think>.*?</think>", "")
      .trim

  private def cType(tpe: String): String = tpe match
    case "i32" | "int"    => "int32_t"
    case "i64" | "long"   => "int64_t"
    case "f32" | "float"  => "float"
    case "f64" | "double" => "double"
    case "string" | "str" => "const char*"
    case other            => throw new IllegalArgumentException(s"Unsupported type: $other")

  private def formatSpec(tpe: String): String = tpe match
    case "i32" | "int"    => "%d"
    case "i64" | "long"   => "%ld"
    case "f32" | "float"  => "%f"
    case "f64" | "double" => "%lf"
    case "string" | "str" => "%s"
    case _                => "%d"

  private def escapeC(s: String): String =
    s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t")

  private def jsonToCLiteral(tpe: String, v: ujson.Value): String = v match
    case ujson.Num(n) =>
      tpe match
        case "i32" | "i64" | "int" | "long" => n.toLong.toString
        case "f32" | "float"                => s"${n}f"
        case _                              => n.toString
    case ujson.Str(s) => s""""${escapeC(s)}""""
    case ujson.True  => "1"
    case ujson.False => "0"
    case other       => throw new IllegalArgumentException(s"Unsupported example value: $other")
