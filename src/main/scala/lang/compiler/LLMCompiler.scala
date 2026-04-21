package lang.compiler

import http.{ChatMessage, CompletionClient}
import lang.source.SourceTemplateEngine
import lang.{BlockDef, FormosaType, StructDef}
import logging.Logger
import prompt.CGenerationPrompt

import java.nio.file.{Files, Path}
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
  )(using ExecutionContext): Future[String] =
    Future {
      val systemPrompt =
        if block.output.tpe == FormosaType.Unit then CGenerationPrompt.renderSystemForEffect
        else CGenerationPrompt.renderSystem
      val sys = ChatMessage("system", systemPrompt)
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
    val completion = client.complete(messages, temperature = requestTemperature)
    middlewares.onLlmCallCompleted(block, attempt, completion, requestTemperature)
    val code = blockPreamble(block, structs) + sanitizeC(completion.content)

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
          s"stderr: ${result.stderr}\nstdout: ${result.stdout}"
      )
    else
      Logger.error("validate", s"✗ tests failed for '${block.name}' (attempt $attempt/$maxAttempts):")
      if result.stderr.nonEmpty then Logger.debug("validate", s"stderr: ${result.stderr}")
      if result.stdout.nonEmpty then Logger.debug("validate", s"stdout: ${result.stdout}")
      Logger.debug("llm", s"retrying '${block.name}'...")
      val failures = Seq(result.stderr, result.stdout).filter(_.nonEmpty).mkString("\n")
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
      allFlows = Map.empty,
      structs = structs
    )

  /** Renders the include/typedef preamble prepended to an LLM-generated block implementation. */
  private def blockPreamble(block: BlockDef, structs: List[StructDef]): String =
    val allTypes = (block.inputs.map(_.tpe) :+ block.output.tpe).toSet
    val needsString = allTypes.contains(FormosaType.String) || structs.nonEmpty
    val isEffect = block.output.tpe == FormosaType.Unit
    val stdioInclude = if isEffect then "#include <stdio.h>\n" else ""
    val stringInclude = if needsString then "#include <string.h>\n" else ""
    val structTypedefs = SourceTemplateEngine.renderStructTypedefs(structs, allTypes)
    SourceTemplateEngine.renderBlockPreamble(stdioInclude + stringInclude, structTypedefs)

  /** Strips markdown fences and reasoning tags from model output before C compilation. */
  private def sanitizeC(s: String): String =
    s.replaceAll("(?s)```c\\s*", "")
      .replaceAll("(?s)```\\s*", "")
      .replaceAll("(?s)<think>.*?</think>", "")
      .trim
