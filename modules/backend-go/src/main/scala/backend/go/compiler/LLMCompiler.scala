package lang.compiler

import http.{ChatMessage, CompletionClient}
import _root_.backend.go.FormosaGoTypeMapping.sanitizeName
import lang.backend.GeneratedArtifact
import lang.model.flow.Flow.StructDef
import lang.model.{BlockDef, BlockKind, FormosaType}
import _root_.backend.go.source.GoSourceTemplateEngine
import lang.{Diagnostic, DiagnosticDomain, DiagnosticRenderer, DiagnosticReport, Result}
import logging.Logger
import prompt.{GoGenerationPrompt, ImplementationPrompt}
import _root_.backend.go.VerifiedGoLowering
import lang.verification.{BlockImplementation, ProgramVerifier, Verifier}

import java.nio.file.{Files, Path}
import java.util.regex.Pattern
import scala.annotation.tailrec
import scala.concurrent.{ExecutionContext, Future}

final class LLMCompiler(
    client: CompletionClient,
    middlewares: CrystallizationMiddlewareChain = CrystallizationMiddlewareChain.empty,
    verifier: Option[Verifier] = None
) extends Compiler:

  private val maxAttempts = 10
  private val requestTemperature = 0.2

  /** Generates and validates Go for one block specification, retrying with compiler feedback when needed.
    *
    * Asset blocks are delegated to the backend-agnostic [[AssetCompiler]]; the linker places the asset content
    * alongside the binary and emits the Go loader separately.
    */
  def generate(
      block: BlockDef,
      structs: List[StructDef] = Nil,
      buildDir: Option[Path] = None
  )(using ExecutionContext): Future[Result[GeneratedArtifact]] =
    val selected = _root_.backend.go.GoBackend.generationStructs(block, structs)
    generateSelected(block, selected, buildDir)

  private def generateSelected(block: BlockDef, structs: List[StructDef], buildDir: Option[Path])(using
      ExecutionContext
  ): Future[Result[GeneratedArtifact]] =
    Future {
      try
        block.kind match
          case BlockKind.Asset(_, _) =>
            Right(AssetCompiler.generate(block, GeneratedArtifact.GoBackendId, client, middlewares, structs))
          case BlockKind.StaticAsset(_, _, _) =>
            sys.error(
              s"LLMCompiler.generate should never be invoked for StaticAsset block '${block.name}'; " +
                s"Crystalliser must short-circuit static assets before reaching the backend compiler"
            )
          case BlockKind.Function if verifier.nonEmpty =>
            BlockImplementation.validateSignature(block).flatMap { _ =>
              val system = ChatMessage("system", ImplementationPrompt.system)
              val user = ChatMessage("user", ImplementationPrompt.user(block, structs))
              retry(block, structs, Seq(system, user), 1, buildDir)
            }
          case BlockKind.Function =>
            val systemPrompt =
              if block.output.tpe == FormosaType.Unit then GoGenerationPrompt.renderSystemForEffect
              else GoGenerationPrompt.renderSystem
            val sys = ChatMessage("system", systemPrompt)
            val user = ChatMessage("user", GoGenerationPrompt.renderUser(block, structs))
            retry(block, structs, Seq(sys, user), 1, buildDir)
      catch
        case error: RuntimeException =>
          Left(DiagnosticReport.one(Diagnostic(DiagnosticDomain.compiling, error.getMessage, None)))
    }

  private case class Rejection(report: DiagnosticReport, repairable: Boolean = true)

  private def candidate(
      block: BlockDef,
      structs: List[StructDef],
      text: String
  ): Either[Rejection, GeneratedArtifact] =
    verifier match
      case None =>
        val source = blockSource(sanitizeGo(block, structs, text))
        Right(GeneratedArtifact.single(GeneratedArtifact.GoBackendId, s"${sanitizeName(block.name)}.go", source))
      case Some(engine) =>
        for
          ir <- BlockImplementation.parse(block, text).left.map(Rejection(_))
          _ <- ProgramVerifier.verifyBlock(ir, engine).left.map { failure =>
            Rejection(failure.report, repairable = failure.counterexample.isDefined)
          }
        yield VerifiedGoLowering.lower(ir).copy(implementation = Some(ir))

  @tailrec
  private def retry(
      block: BlockDef,
      structs: List[StructDef],
      messages: Seq[ChatMessage],
      attempt: Int,
      buildDir: Option[Path]
  ): Result[GeneratedArtifact] =
    Logger.debug("llm", s"sending request for '${block.name}' (attempt $attempt/$maxAttempts)")
    val completion = client.complete(messages, temperature = requestTemperature)
    middlewares.onLlmCallCompleted(block, attempt, completion, requestTemperature)
    val checked = candidate(block, structs, completion.content).flatMap { artifact =>
      validate(block, structs, artifact.primaryContent, buildDir).left.map(Rejection(_)).map(_ => artifact)
    }
    checked match
      case Right(artifact) => Right(artifact)
      case Left(Rejection(report, repairable)) =>
        val failures = DiagnosticRenderer.render(report)
        Logger.error("validate", s"Validation failed for '${block.name}' (attempt $attempt/$maxAttempts):\n$failures")
        // Solver/tool failures and impossible preconditions cannot be repaired by changing a candidate.
        if !repairable then Left(report)
        else if attempt >= maxAttempts then
          Left(
            report ++ DiagnosticReport.one(
              Diagnostic(
                DiagnosticDomain.compiling,
                s"Block '${block.name}' failed validation after $maxAttempts attempts."
              )
            )
          )
        else
          val (previous, request) = verifier match
            case Some(_) =>
              completion.content -> s"$failures\nCorrect the implementation. Return only the complete scalar IR."
            case None =>
              val code = sanitizeGo(block, structs, completion.content)
              val types = block.inputs.map(_.tpe) :+ block.output.tpe
              code -> GoGenerationPrompt.renderRetry(code, failures, structs, types)
          val next = messages :+ ChatMessage("assistant", previous) :+ ChatMessage("user", request)
          retry(block, structs, next, attempt + 1, buildDir)

  private def validate(
      block: BlockDef,
      structs: List[StructDef],
      source: String,
      buildDir: Option[Path]
  ): Result[Unit] =
    Logger.debug("llm", s"received ${source.linesIterator.length} lines for '${block.name}':\n$source\n")
    Logger.debug("validate", s"building and running Go harness for '${block.name}'")

    val harness = buildValidationHarness(block, structs)
    val result = GoToolchain.compileAndRun(
      List(
        "types.go" -> GoSourceTemplateEngine.renderTypesFile(structs),
        "block.go" -> source,
        "harness.go" -> harness
      ),
      GoToolchain.DefaultGoPath
    )

    if result.success then
      if block.tests.nonEmpty then
        buildDir.foreach { dir =>
          val diagnosticsDir = dir.resolve(".diagnostics").resolve("harnesses")
          Files.createDirectories(diagnosticsDir)
          val artifact = diagnosticsDir.resolve(s"${sanitizeName(block.name)}_harness.go")
          Files.writeString(artifact, harness)
          Logger.debug("validate", s"harness written -> $artifact")
        }
      Logger.info("validate", s"✓ all ${block.tests.size} test(s) passed for '${block.name}'")
      Right(())
    else Result.failure(DiagnosticDomain.compiling, LLMCompiler.renderValidationFailure(result))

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

  private def blockSource(functionCode: String): String =
    GoSourceTemplateEngine.renderGoFile(
      List("bytes", "encoding/json", "fmt", "html", "math", "os", "strconv", "strings", "time", "unicode/utf8"),
      s"""|var (
          |  _ = bytes.Equal
          |  _ = json.Marshal
          |  _ = fmt.Sprintf
          |  _ = html.EscapeString
          |  _ = math.Abs
          |  _ = os.Stdout
          |  _ = strconv.Itoa
          |  _ = strings.Builder{}
          |  _ = time.Now
          |  _ = utf8.ValidString
          |)
          |
          |$functionCode""".stripMargin
    )

  private def sanitizeGo(block: BlockDef, structs: List[StructDef], s: String): String =
    val typeDefs = GoSourceTemplateEngine.renderTypeDefinitions(structs, block.inputs.map(_.tpe) :+ block.output.tpe)
    val sanitized = s
      .replaceAll("(?s)```go\\s*", "")
      .replaceAll("(?s)```\\s*", "")
      .replaceAll("(?s)<think>.*?</think>", "")
      .trim
    LLMCompiler.stripKnownBoilerplate(sanitized, typeDefs)

object LLMCompiler:
  private[compiler] def stripKnownBoilerplate(code: String, knownTypes: String): String =
    stripLeadingBoilerplate(code, knownTypes.trim, typeAliases(knownTypes))

  @tailrec
  private def stripLeadingBoilerplate(code: String, knownTypes: String, aliases: List[String]): String =
    val trimmed = code.dropWhile(_.isWhitespace)
    if trimmed.startsWith("package ") then
      val remaining = trimmed.linesIterator.drop(1).mkString("\n")
      stripLeadingBoilerplate(remaining, knownTypes, aliases)
    else if trimmed.startsWith("import (") then
      val end = trimmed.indexOf(")")
      if end >= 0 then stripLeadingBoilerplate(trimmed.drop(end + 1), knownTypes, aliases)
      else trimmed
    else if trimmed.startsWith("import ") then
      val remaining = trimmed.linesIterator.drop(1).mkString("\n")
      stripLeadingBoilerplate(remaining, knownTypes, aliases)
    else if knownTypes.nonEmpty && trimmed.startsWith(knownTypes) then
      stripLeadingBoilerplate(trimmed.drop(knownTypes.length), knownTypes, aliases)
    else
      leadingKnownTypeLength(trimmed, aliases) match
        case Some(length) => stripLeadingBoilerplate(trimmed.drop(length), knownTypes, aliases)
        case None         => trimmed

  private def typeAliases(types: String): List[String] =
    """(?m)^type\s+([A-Za-z_][A-Za-z0-9_]*)\s+struct\s*\{""".r.findAllMatchIn(types).map(_.group(1)).toList

  private def leadingKnownTypeLength(code: String, aliases: List[String]): Option[Int] =
    aliases.view.flatMap { alias =>
      val pattern =
        ("""(?s)^type\s+""" + Pattern.quote(alias) + """\s+struct\s*\{.*?\}\s*""").r
      pattern.findPrefixMatchOf(code).map(_.end)
    }.headOption

  private[compiler] def renderValidationFailure(result: GoToolchain.CompileResult): String =
    val sections = List(
      Option.when(result.stderr.nonEmpty)(s"stderr:\n${indent(result.stderr)}"),
      Option.when(result.stdout.nonEmpty)(s"stdout:\n${indent(result.stdout)}")
    ).flatten

    if sections.nonEmpty then sections.mkString("\n")
    else s"go exited with code ${result.exitCode}, but produced no stderr/stdout"

  private def indent(text: String): String =
    text.linesIterator.map("  " + _).mkString("\n")
