package lang.compiler

import _root_.backend.go.FormosaGoTypeMapping.sanitizeName
import _root_.backend.go.source.GoSourceTemplateEngine
import lang.backend.{FailedExample, ImplementationFailure, ImplementationStage}
import lang.model.BlockDef
import lang.model.flow.Flow.StructDef
import lang.{Diagnostic, DiagnosticDomain, DiagnosticReport}
import logging.Logger
import prompt.GoGenerationPrompt

import scala.concurrent.duration.*

/** Compiles one block with its tests and runs them. Generated and supplied code share this check. */
object GoBlockValidator:
  val TimeLimit: FiniteDuration = 60.seconds

  def harness(block: BlockDef, structs: List[StructDef]): String =
    TestHarnessGenerator.renderCallableTests(
      callableName = block.name,
      tests = block.tests,
      blockDefs = Map(block.name -> block),
      builtinDefs = Map.empty,
      generatedDefs = Map.empty,
      allFlows = Map.empty,
      structs = structs
    )

  def validate(
      block: BlockDef, structs: List[StructDef], source: String, limit: FiniteDuration = TimeLimit
  ): Either[ImplementationFailure, Unit] =
    // Without this line a block that has no tests could compile with the wrong signature and fail in the linker.
    val binding = s"var _ ${GoGenerationPrompt.functionType(block)} = ${sanitizeName(block.name)}"
    val result = GoToolchain.compileAndRun(
      List(
        "types.go" -> GoSourceTemplateEngine.renderTypesFile(structs),
        "block.go" -> source,
        "binding.go" -> GoSourceTemplateEngine.renderGoFile(Nil, binding),
        "harness.go" -> harness(block, structs)
      ),
      GoToolchain.DefaultGoPath,
      Some(limit)
    )
    def failure(stage: ImplementationStage, message: String, examples: List[FailedExample] = Nil) =
      Left(ImplementationFailure(
        stage, DiagnosticReport.one(Diagnostic(DiagnosticDomain.compiling, message)), examples))

    if !result.started then failure(ImplementationStage.Build, LLMCompiler.renderValidationFailure(result))
    else if result.timedOut then
      failure(ImplementationStage.Tests, s"The tests for '${block.name}' did not finish within $limit")
    else if !result.success then
      failure(ImplementationStage.Tests, LLMCompiler.renderValidationFailure(result), examples(block, result.stdout))
    // The harness prints OK last. Exiting early with code 0 must not count as a pass.
    else if !result.stdout.endsWith("OK") then
      failure(ImplementationStage.Tests, s"'${block.name}' ended the program before its tests finished")
    else
      Logger.info("validate", s"✓ all ${block.tests.size} test(s) passed for '${block.name}'")
      Right(())

  /** Reads the failure lines that [[TestHarnessGenerator]] prints. */
  private def examples(block: BlockDef, output: String): List[FailedExample] =
    val lines = output.linesIterator.toVector
    val prefix = s"FAIL ${block.name} :: "
    lines.indices.toList.filter(i => lines(i).startsWith(prefix)).map { i =>
      val Array(test, assertion) = lines(i).stripPrefix(prefix).split(" :: ", 2).padTo(2, "")
      def value(offset: Int, label: String) =
        lines.lift(i + offset).map(_.trim).filter(_.startsWith(label)).map(_.stripPrefix(label).trim)
      FailedExample(test, assertion, value(1, "actual "), value(2, "expected "))
    }
