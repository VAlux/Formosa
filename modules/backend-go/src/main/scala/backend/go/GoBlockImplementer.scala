package backend.go

import _root_.backend.go.FormosaGoTypeMapping.sanitizeName
import _root_.backend.go.source.GoSourceTemplateEngine
import _root_.lang.backend.*
import _root_.lang.compiler.{GoBlockValidator, GoToolchain}
import _root_.lang.model.BlockDef
import _root_.lang.model.flow.Flow.StructDef
import _root_.lang.{Diagnostic, DiagnosticDomain, DiagnosticReport}
import prompt.GoGenerationPrompt

object GoBlockImplementer extends BlockImplementer:
  def describe(block: BlockDef, structs: List[StructDef]): ImplementationRequest =
    val types = GoSourceTemplateEngine.renderTypeDefinitions(structs, block.inputs.map(_.tpe) :+ block.output.tpe)
    ImplementationRequest(GoGenerationPrompt.signature(block), types.trim, GoGenerationPrompt.Imports)

  def validate(
      block: BlockDef, structs: List[StructDef], artifact: GeneratedArtifact
  ): Either[ImplementationFailure, Unit] = GoBlockValidator.validate(block, structs, artifact.primaryContent)

  def read(block: BlockDef, structs: List[StructDef], source: String): Either[ImplementationFailure, GeneratedArtifact] =
    val name = sanitizeName(block.name)
    for
      _ <- ensure(!hasDirective(source), "Go build constraints and directives are not allowed")
      formatted <- run(GoToolchain.gofmt(withPackage(source)))
      code = formatted + "\n"
      declared = declarations(code)
      _ <- ensure(
        declared == List(s"func $name"),
        s"Expected one top-level function named '$name'. " +
          (if declared.isEmpty then "Found none" else s"Found ${declared.mkString(", ")}") +
          ". Blocks share one Go package, so put helpers inside the function"
      )
      imports <- run(GoToolchain.imports(code))
      unsupported = imports.linesIterator.filterNot(GoGenerationPrompt.Imports.contains).toList
      _ <- ensure(
        unsupported.isEmpty,
        s"Unsupported imports: ${unsupported.mkString(", ")}. Allowed: ${GoGenerationPrompt.Imports.mkString(", ")}"
      )
    yield GeneratedArtifact.single(GeneratedArtifact.GoBackendId, s"$name.go", code)

  private def reject(message: String) = Left(ImplementationFailure(
    ImplementationStage.Source, DiagnosticReport.one(Diagnostic(DiagnosticDomain.compiling, message))))

  private def ensure(condition: Boolean, message: => String): Either[ImplementationFailure, Unit] =
    if condition then Right(()) else reject(message)

  private def run(result: GoToolchain.CompileResult): Either[ImplementationFailure, String] =
    if result.success then Right(result.stdout) else reject(result.stderr)

  private def hasDirective(source: String): Boolean = source.linesIterator.map(_.trim).exists { line =>
    line.startsWith("//go:") || line.startsWith("// +build")
  }

  /** Adding the clause on the first line keeps the line numbers in Go errors correct. */
  private def withPackage(source: String): String =
    "(?m)^[ \\t]*package[ \\t]+(\\w+)".r.findFirstMatchIn(mask(source)) match
      case None         => s"package main; $source"
      case Some(clause) => source.substring(0, clause.start(1)) + "main" + source.substring(clause.end(1))

  /** gofmt puts every top-level declaration in column one. */
  private def declarations(formatted: String): List[String] =
    "(?m)^(func|var|const|type)\\b[ \\t]*(\\w*)".r.findAllMatchIn(mask(formatted)).map { found =>
      s"${found.group(1)} ${found.group(2)}".trim
    }.toList

  /** Blanks out comments and literals, keeping every offset and line break. */
  private[go] def mask(source: String): String =
    val out = source.toCharArray
    def end(start: Int, close: String, escapes: Boolean): Int =
      var i = start
      while i < source.length && !source.startsWith(close, i) do i += (if escapes && source(i) == '\\' then 2 else 1)
      (i + close.length).min(source.length)
    var i = 0
    while i < source.length do
      val next =
        if source.startsWith("//", i) then end(i + 2, "\n", false)
        else if source.startsWith("/*", i) then end(i + 2, "*/", false)
        else source(i) match
          case '`'                => end(i + 1, "`", false)
          case quote @ ('"' | '\'') => end(i + 1, quote.toString, true)
          case _                  => i
      if next == i then i += 1
      else
        (i until next).foreach(k => if out(k) != '\n' then out(k) = ' ')
        i = next
    new String(out)
