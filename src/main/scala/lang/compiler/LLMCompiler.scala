package lang.compiler

import http.{ChatMessage, CompletionClient}
import lang.{BlockDef, FormosaType, StructDef}
import lang.FormosaTypeMapping.*
import lang.source.SourceTemplateEngine
import logging.Logger
import prompt.CGenerationPrompt

import java.nio.file.{Files, Path}
import scala.concurrent.{ExecutionContext, Future}

final class LLMCompiler(client: CompletionClient) extends Compiler:

  private val maxAttempts = 10

  /** Generates and validates C for one block specification, retrying with compiler feedback when needed. */
  def generate(
      block: BlockDef,
      structs: List[StructDef] = Nil,
      buildDir: Option[Path] = None
  )(using ExecutionContext): Future[String] =
    Future {
      val systemPrompt =
        if block.output.tpe == FormosaType.Unit then CGenerationPrompt.renderSystemForEffect
        else CGenerationPrompt.renderSystem
      val sys  = ChatMessage("system", systemPrompt)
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
      if block.examples.nonEmpty then
        buildDir.foreach { dir =>
          Files.createDirectories(dir)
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
        :+ ChatMessage("user", CGenerationPrompt.renderRetry(code, failures, structs, block.inputs.map(_.tpe) :+ block.output.tpe))
      retry(block, structs, nextMessages, attempt + 1, buildDir)

  /** Builds the per-block C validation harness used to check crystallized output against markdown examples.
    *
    * Struct and array typedefs are inlined here so the harness matches the exact type surface that was shown to the
    * model during generation.
    */
  private def buildValidationHarness(
      block: BlockDef,
      _fnSource: String,
      structMap: Map[String, StructDef]
  ): String =
    val structNames = structMap.keySet
    val cName   = CGenerationPrompt.sanitizeName(block.name)
    val params  = SourceTemplateEngine.getBlockParams(block, structNames)
    val retType = mapType(block.output.tpe)
    val outTpe  = block.output.tpe
    val isStruct = outTpe match
      case FormosaType.Named(name) => structMap.contains(name)
      case _                       => false
    val isString = outTpe == FormosaType.String

    val tests = block.examples.zipWithIndex
      .map { case (ex, i) =>
        val args = block.inputs
          .zip(ex.args.value)
          .map { case (port, v) => jsonToCLiteral(port.tpe, v, structMap) }
          .mkString(", ")

        if isStruct then
          val sd = outTpe match
            case FormosaType.Named(name) => structMap(name)
            case _ => sys.error(s"Internal: expected Named type for struct harness generation, got ${outTpe.render}")
          val expected = jsonToCLiteral(outTpe, ex.value, structMap)
          val fieldConds = sd.fields
            .map { f =>
              if f.tpe == FormosaType.String then s"""strcmp(got.${f.name}, exp.${f.name}) != 0"""
              else s"got.${f.name} != exp.${f.name}"
            }
            .mkString(" || ")
          val failPrintf = sd.fields.map(f => s"got.${f.name}").mkString(", ")
          val failFmt    = sd.fields.map(f => s"${f.name}=${getFormat(f.tpe)}").mkString(", ")
          SourceTemplateEngine.renderStructTestCase(retType, cName, args, expected, fieldConds, failFmt, failPrintf, i)
        else
          val expected    = jsonToCLiteral(outTpe, ex.value, structMap)
          val cond        = if isString then s"strcmp(got, $expected) != 0" else s"got != $expected"
          val argsMsg     = args.replace("\"", "\\\"")
          val expectedMsg = expected.replace("\"", "\\\"")
          SourceTemplateEngine.renderScalarTestCase(retType, cName, args, expected, cond, argsMsg, expectedMsg, getFormat(outTpe), i)
      }
      .mkString("\n")

    val decl = if block.examples.isEmpty then "" else "  int failed = 0;\n"

    val check =
      if block.examples.isEmpty then ""
      else "\n  if (failed) return 1;\n  printf(\"OK\");"

    val structTypedefs =
      SourceTemplateEngine.renderStructTypedefs(structMap.values.toList.sortBy(_.name), block.inputs.map(_.tpe) :+ block.output.tpe)
    val extraIncludes  = if isString || isStruct then "#include <string.h>" else ""
    SourceTemplateEngine.renderValidationHarness(structTypedefs, extraIncludes, retType, cName, params, decl, tests, check)

  /** Renders the include/typedef preamble prepended to an LLM-generated block implementation. */
  private def blockPreamble(block: BlockDef, structs: List[StructDef]): String =
    val allTypes    = (block.inputs.map(_.tpe) :+ block.output.tpe).toSet
    val needsString = allTypes.contains(FormosaType.String) || structs.nonEmpty
    val isEffect    = block.output.tpe == FormosaType.Unit
    val stdioInclude  = if isEffect then "#include <stdio.h>\n" else ""
    val stringInclude = if needsString then "#include <string.h>\n" else ""
    val structTypedefs = SourceTemplateEngine.renderStructTypedefs(structs, allTypes)
    SourceTemplateEngine.renderBlockPreamble(stdioInclude + stringInclude, structTypedefs)

  /** Strips markdown fences and reasoning tags from model output before C compilation. */
  private def sanitizeC(s: String): String =
    s.replaceAll("(?s)```c\\s*", "")
      .replaceAll("(?s)```\\s*", "")
      .replaceAll("(?s)<think>.*?</think>", "")
      .trim
