package lang.parser

import lang.*
import lang.model.flow.Flow.CallableTest
import lang.model.flow.FlowStmt
import java.nio.file.Path

/** Public entry points for .fz source and module loading. */
object Parser:
  def extensionError(path: String): String =
    if path.endsWith(".md") then s"Markdown source '$path' is no longer supported. Migrate to .fz."
    else s"Expected a .fz source file, got '$path'"

  /** Parses Formosa source text directly into a [[ProgramDef]]. Use [[parseProgramDef(file:Path)]] to load
    * from disk and follow `@import` directives transitively.
    */
  def parseProgramDef(src: String): Result[ProgramDef] =
    parseRaw(src).flatMap { case (_, raw) => buildProgramDef(raw) }

  /** Loads the program at `file`, resolving all transitive `@import` directives into a single merged
    * [[ProgramDef]].
    */
  def parseProgramDef(file: Path): Result[ProgramDef] =
    ImportResolver.load(file.toAbsolutePath.normalize())

  /** Parses `src` into a [[RawProgramDef]] alongside the `@import` directives declared in its prelude. No desugaring
    * or cross-definition validation is performed yet; that work is deferred to [[buildProgramDef]] so the import
    * resolver can merge raw definitions from multiple files before validating.
    */
  def parseRaw(
      src: String,
      sourcePath: String = "<input>"
  ): Result[(List[ImportDirective], RawProgramDef)] =
    new SourceReader(src, sourcePath).read()

  def extractImportPaths(src: String): List[String] =
    new SourceReader(src, "<input>").prelude(importsOnly = true).map(_.path)

  /** Validates and desugars a [[RawProgramDef]] into a [[ProgramDef]]. Intended for callers (notably the import
    * resolver) that need to merge raw definitions from multiple files before semantic validation runs.
    */
  private[lang] def buildProgramDef(raw: RawProgramDef): Result[ProgramDef] = ProgramBuilder.build(raw)

  /** @return the set of callee names used by `stmt`. Re-exposes [[CalleeCollector]] for downstream consumers that
    *         only need callee analysis.
    */
  def collectStmtCallees(stmt: FlowStmt): Set[String] = CalleeCollector.collectStmtCallees(stmt)

  /** @return the set of callee names referenced by `test`'s assertions and flow statements. */
  def collectTestCallees(test: CallableTest): Set[String] = CalleeCollector.collectTestCallees(test)
