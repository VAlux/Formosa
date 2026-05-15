package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.*
import lang.model.*
import lang.model.flow.Flow.CallableTest
import lang.model.flow.FlowStmt

import java.nio.file.Path
import scala.util.control.NonFatal

/** Public entry point for the markdown parser.
  *
  * Parsing happens in two cooperating passes:
  *   1. [[SourceLayoutScanner]] performs a line-based pre-pass that captures `@import`/`@asset`/`@derives`
  *      directives and indexes every callable heading so diagnostics can be relocated by file/line.
  *   2. A fastparse grammar (this object's [[parser]] rule) consumes the file and produces a [[RawProgramDef]] of
  *      structs, builtins, blocks and surface-flow definitions.
  *
  * After raw parsing, [[ProgramBuilder]] validates and desugars the combined raw programs (potentially merged across
  * `@import`ed files) into a typed [[ProgramDef]].
  */
object Parser:

  /** Parses Formosa markdown source text directly into a [[ProgramDef]]. Use [[parseProgramDef(file:Path)]] to load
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
    val normalised = if src.endsWith("\n") then src else src + "\n"
    val layout = SourceLayoutScanner.scan(src, sourcePath)

    try
      parse(normalised, p => parser(using p)) match
        case Parsed.Success(value, _) =>
          if layout.diagnostics.nonEmpty then Left(DiagnosticReport.fromSeq(layout.diagnostics).get)
          else Right((layout.imports, partitionRawProgram(value, layout)))
        case failure: Parsed.Failure =>
          Left(
            DiagnosticReport.one(
              Diagnostic(
                domain = DiagnosticDomain.parsing,
                message = failure.trace().longAggregateMsg,
                source = Some(SourceRef.fromIndex(sourcePath, normalised, failure.index))
              )
            )
          )
    catch
      case NonFatal(error) =>
        Left(DiagnosticReport.one(parseExceptionToDiagnostic(error, layout, src, sourcePath)))

  /** Extracts the `@import` paths declared in `src`'s prelude. Available as a quick check for tooling that does not
    * need full parsing.
    */
  def extractImportPaths(src: String): List[String] =
    SourceLayoutScanner.scan(src, "<input>").imports.map(_.path)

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

  private def partitionRawProgram(value: Seq[Product], layout: SourceLayout): RawProgramDef =
    RawProgramDef(
      structs = value.collect { case s: StructDef => s }.toList,
      blocks = value.collect { case b: BlockDef => b }.toList,
      builtins = value.collect { case b: BuiltinDef => b }.toList,
      rawFlows = value.collect { case rf: RawFlow => rf }.toList,
      assets = layout.assets,
      derives = layout.derives,
      sources = layout.sources
    )

  private def parser[$: P]: P[Seq[Product]] =
    P(topLevel.rep.map(_.flatten))

  private def topLevel[$: P]: P[Option[Product]] =
    val defParser =
      StructParser.structDecl |
        BuiltinParser.builtin |
        BlockParser.effect |
        AssetParser.staticAssetBlock |
        AssetParser.assetBlock |
        BlockParser.block |
        FlowParser.flow
    P(defParser.map(Some(_)) | skipItem.map(_ => None))

  /** Tolerant skip: consumes one item that is not a block or flow heading. Handles HR separators (`---`), blank
    * lines, and any other content line.
    */
  private def skipItem[$: P]: P[Unit] =
    import ParserKit.{anyLine, nl}
    P("---" ~ CharsWhile(_ != '\n', 0) ~ nl | nl | anyLine)

  /** Translates `sys.error`s thrown by the body parsers into source-located diagnostics. The error message format is
    * an informal convention: `<OwnerKind> '<OwnerName>' line <relativeLine>: <detail>`. When that shape is matched,
    * we recover the absolute line by adding the callable's body-start offset from [[SourceLayout]].
    */
  private def parseExceptionToDiagnostic(
      error: Throwable,
      layout: SourceLayout,
      src: String,
      sourcePath: String
  ): Diagnostic =
    val message = Option(error.getMessage).getOrElse(error.getClass.getSimpleName)
    val relativeLinePattern = raw"^(.+?) '([^']+)' line (\d+): (.+)$$".r
    val ownerPattern = raw"^(.+?) '([^']+)'(?: .*)?$$".r

    message match
      case relativeLinePattern(ownerKind, ownerName, relativeLine, detail) =>
        val source = layout.callableBodyStartLines
          .get(ownerKind -> ownerName)
          .map(startLine =>
            val actualLine = startLine + relativeLine.toInt - 1
            SourceRef(path = sourcePath, line = actualLine, snippet = src.linesIterator.toVector.lift(actualLine - 1))
          )
          .orElse(layout.sources.callable(ownerKind, ownerName))
        Diagnostic(DiagnosticDomain.parsing, detail, source)
      case ownerPattern(ownerKind, ownerName) =>
        Diagnostic(DiagnosticDomain.parsing, message, layout.sources.callable(ownerKind, ownerName))
      case _ =>
        Diagnostic(
          DiagnosticDomain.parsing,
          message,
          Some(SourceRef(path = sourcePath, line = 1, snippet = src.linesIterator.toVector.headOption))
        )
