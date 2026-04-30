package lang.compiler

import http.{ChatMessage, CompletionClient}
import lang.model.flow.Flow.StructDef
import lang.model.{BlockDef, FormosaType}
import lang.source.SourceTemplateEngine
import lang.{Diagnostic, DiagnosticDomain, DiagnosticReport, Result}
import logging.Logger
import prompt.CGenerationPrompt

import java.nio.file.{Files, Path}
import java.util.regex.Pattern
import scala.annotation.tailrec
import scala.concurrent.{ExecutionContext, Future}

final class LLMCompiler(
    client: CompletionClient,
    middlewares: CrystallizationMiddlewareChain = CrystallizationMiddlewareChain.empty
) extends Compiler:

  private val maxAttempts = 10
  private val requestTemperature = 0.2

  /** Generates and validates C for one block specification, retrying with compiler feedback when needed. */
  def generate(
      block: BlockDef,
      structs: List[StructDef] = Nil,
      buildDir: Option[Path] = None
  )(using ExecutionContext): Future[Result[String]] =
    Future {
      try
        val systemPrompt =
          if block.output.tpe == FormosaType.Unit then CGenerationPrompt.renderSystemForEffect
          else CGenerationPrompt.renderSystem
        val sys = ChatMessage("system", systemPrompt)
        val user = ChatMessage("user", CGenerationPrompt.renderUser(block, structs))
        Right(retry(block, structs, messages = Seq(sys, user), attempt = 1, buildDir = buildDir))
      catch
        case error: RuntimeException =>
          Left(
            DiagnosticReport.one(
              Diagnostic(
                DiagnosticDomain.compiling,
                error.getMessage,
                None
              )
            )
          )
    }

  @tailrec
  private def retry(
      block: BlockDef,
      structs: List[StructDef],
      messages: Seq[ChatMessage],
      attempt: Int,
      buildDir: Option[Path]
  ): String =
    Logger.debug("llm", s"sending request for '${block.name}' (attempt $attempt/$maxAttempts)")
    val completion = client.complete(messages, temperature = requestTemperature)
    middlewares.onLlmCallCompleted(block, attempt, completion, requestTemperature)
    val code = blockPreamble(block, structs) + sanitizeC(block, structs, completion.content)

    Logger.debug("llm", s"received ${code.linesIterator.length} lines for '${block.name}':\n$code\n")
    Logger.debug("validate", s"compiling and running harness for '${block.name}'")

    val harness = buildValidationHarness(block, structs)
    val result = ClangCompiler.compileAndRun(code, harness)

    if result.success then
      if block.tests.nonEmpty then
        buildDir.foreach { dir =>
          Files.createDirectories(dir)
          val artifact = dir.resolve(s"${block.name}_harness.c")
          Files.writeString(artifact, harness)
          Logger.debug("validate", s"harness written → $artifact")
        }
      Logger.info("validate", s"✓ all ${block.tests.size} test(s) passed for '${block.name}'")
      code
    else if attempt >= maxAttempts then
      sys.error(
        s"Block '${block.name}' failed validation after $maxAttempts attempts.\n" +
          LLMCompiler.renderValidationFailure(result)
      )
    else
      val failures = LLMCompiler.renderValidationFailure(result)
      Logger.error("validate", s"✗ tests failed for '${block.name}' (attempt $attempt/$maxAttempts):\n$failures")
      val nextMessages = messages
        :+ ChatMessage("assistant", code)
        :+ ChatMessage(
          "user",
          CGenerationPrompt.renderRetry(code, failures, structs, block.inputs.map(_.tpe) :+ block.output.tpe)
        )
      retry(block, structs, nextMessages, attempt + 1, buildDir)

  /** Builds the per-block validation harness used to check crystallized output against callable tests. */
  private def buildValidationHarness(block: BlockDef, structs: List[StructDef]): String =
    TestHarnessGenerator.renderCallableTests(
      callableName = block.name,
      tests = block.tests,
      blockDefs = Map(block.name -> block),
      builtinDefs = Map.empty,
      generatedDefs = Map.empty,
      allFlows = Map.empty,
      structs = structs
    )

  /** Renders the include/typedef preamble prepended to an LLM-generated block implementation. */
  private def blockPreamble(block: BlockDef, structs: List[StructDef]): String =
    val allTypes = (block.inputs.map(_.tpe) :+ block.output.tpe).toSet
    val needsString = allTypes.contains(FormosaType.String) || structs.nonEmpty
    val isEffect = block.output.tpe == FormosaType.Unit
    val needsStdio = isEffect || needsString
    val stdioInclude = if needsStdio then "#include <stdio.h>\n" else ""
    val stringInclude = if needsString then "#include <string.h>\n" else ""
    val structTypedefs = blockScopedTypedefs(block, structs)
    SourceTemplateEngine.renderBlockPreamble(stdioInclude + stringInclude, structTypedefs)

  /** Strips markdown fences and reasoning tags from model output before C compilation. */
  private def sanitizeC(block: BlockDef, structs: List[StructDef], s: String): String =
    val typedefs = blockScopedTypedefs(block, structs)
    val sanitized = s
      .replaceAll("(?s)```c\\s*", "")
      .replaceAll("(?s)```\\s*", "")
      .replaceAll("(?s)<think>.*?</think>", "")
      .trim
    LLMCompiler.stripKnownBoilerplate(sanitized, typedefs)

  private def blockScopedTypedefs(block: BlockDef, structs: List[StructDef]): String =
    val allTypes = (block.inputs.map(_.tpe) :+ block.output.tpe).toSet
    SourceTemplateEngine.renderStructTypedefs(structs, allTypes)

object LLMCompiler:
  private[compiler] def stripKnownBoilerplate(code: String, knownTypedefs: String): String =
    stripLeadingBoilerplate(code, knownTypedefs.trim, typedefAliases(knownTypedefs))

  @tailrec
  private def stripLeadingBoilerplate(code: String, knownTypedefs: String, knownTypedefAliases: List[String]): String =
    val trimmed = code.dropWhile(_.isWhitespace)
    if trimmed.startsWith("#include") then
      val remaining = trimmed.linesIterator
        .dropWhile { line =>
          val stripped = line.trim
          stripped.isEmpty || stripped.startsWith("#include")
        }
        .mkString("\n")
      stripLeadingBoilerplate(remaining, knownTypedefs, knownTypedefAliases)
    else if knownTypedefs.nonEmpty && trimmed.startsWith(knownTypedefs)
    then stripLeadingBoilerplate(trimmed.drop(knownTypedefs.length), knownTypedefs, knownTypedefAliases)
    else
      leadingKnownTypedefLength(trimmed, knownTypedefAliases) match
        case Some(length) =>
          stripLeadingBoilerplate(trimmed.drop(length), knownTypedefs, knownTypedefAliases)
        case None =>
          trimmed

  private def typedefAliases(typedefs: String): List[String] =
    """(?m)^}\s*([A-Za-z_][A-Za-z0-9_]*)\s*;""".r.findAllMatchIn(typedefs).map(_.group(1)).toList

  private def leadingKnownTypedefLength(code: String, aliases: List[String]): Option[Int] =
    aliases.view.flatMap { alias =>
      val pattern =
        ("""(?s)^typedef\s+struct(?:\s+[A-Za-z_][A-Za-z0-9_]*)?\s*\{.*?\}\s*""" +
          Pattern.quote(alias) +
          """\s*;\s*""").r
      pattern.findPrefixMatchOf(code).map(_.end)
    }.headOption

  private[compiler] def renderValidationFailure(result: ClangCompiler.CompileResult): String =
    val sections = List(
      Option.when(result.stderr.nonEmpty)(s"stderr:\n${indent(result.stderr)}"),
      Option.when(result.stdout.nonEmpty)(s"stdout:\n${indent(result.stdout)}")
    ).flatten

    if sections.nonEmpty then sections.mkString("\n")
    else s"compiler exited with code ${result.exitCode}, but produced no stderr/stdout"

  private def indent(text: String): String =
    text.linesIterator.map("  " + _).mkString("\n")
