package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.*
import lang.parser.ParserKit.portList

import scala.collection.mutable.ListBuffer

/** Aggregated structural information about a markdown source file: top-level directives, callable headings and the
  * line on which each callable's body begins. Used both for definition discovery and for mapping fastparse error
  * line numbers back to absolute source locations.
  */
private[parser] case class SourceLayout(
    imports: List[ImportDirective],
    assets: List[RawAssetDef],
    derives: List[RawDeriveDef],
    sources: ProgramSources,
    callableBodyStartLines: Map[(String, String), Int],
    diagnostics: List[Diagnostic]
)

/** Performs a fast, regex/string-based pre-pass over the markdown source to extract `@import`, `@asset` and
  * `@derives` directives, locate every callable heading (struct, builtin, effect, block, flow), and remember the
  * starting line number of each callable body so later diagnostics can be relocated to the correct source line.
  *
  * The scanner is purely structural: it never parses Formosa expressions and never decides whether a definition is
  * valid. It only produces enough metadata that the fastparse-based [[Parser]] and the semantic [[ProgramBuilder]]
  * can attach accurate [[lang.SourceRef]]s to their diagnostics.
  */
private[parser] object SourceLayoutScanner:

  private val assetPattern = raw"^@asset\s+(\S+)\s+as\s+([A-Za-z_][A-Za-z0-9_]*)(\(.*\))?\s*$$".r
  private val derivePattern =
    raw"^@derives\s+([A-Za-z_][A-Za-z0-9_]*)\s+as\s+([A-Za-z_][A-Za-z0-9_]*)(?:\s*,\s*([A-Za-z_][A-Za-z0-9_]*))?\s*$$".r

  def scan(src: String, sourcePath: String): SourceLayout =
    val lines = src.linesIterator.toVector
    val diagnostics = ListBuffer.empty[Diagnostic]

    def sourceAt(lineIdx: Int): SourceRef =
      SourceRef(path = sourcePath, line = lineIdx + 1, snippet = lines.lift(lineIdx))

    val prelude = scanPrelude(lines)
    val imports = collectImports(prelude, sourceAt)
    val (assets, preludeGenerated) = collectAssets(prelude, sourceAt, diagnostics)
    val callables = scanCallables(lines, sourceAt, diagnostics)

    SourceLayout(
      imports = imports,
      assets = assets,
      derives = callables.derives.toList,
      sources = ProgramSources(
        structs = callables.structs.toMap,
        blocks = callables.blocks.toMap,
        builtins = callables.builtins.toMap,
        generatedCallables = (preludeGenerated ++ callables.generated).toMap,
        flows = callables.flows.toMap,
        tests = callables.tests.toMap
      ),
      callableBodyStartLines = callables.bodyStarts.toMap,
      diagnostics = diagnostics.toList
    )

  /** Drops leading blank lines and takes lines while they look like prelude directives. */
  private def scanPrelude(lines: Vector[String]): Vector[(String, Int)] =
    lines.zipWithIndex
      .dropWhile { case (line, _) => line.isBlank }
      .takeWhile { case (line, _) => isPreludeDirective(line) }

  private def isPreludeDirective(line: String): Boolean =
    val trimmed = line.trim
    trimmed.isBlank || trimmed.startsWith("@import") || trimmed.startsWith("@asset")

  private def collectImports(prelude: Vector[(String, Int)], sourceAt: Int => SourceRef): List[ImportDirective] =
    prelude
      .collect {
        case (line, idx) if line.trim.startsWith("@import") =>
          ImportDirective(line.trim.stripPrefix("@import").trim, sourceAt(idx))
      }
      .toList

  private def collectAssets(
      prelude: Vector[(String, Int)],
      sourceAt: Int => SourceRef,
      diagnostics: ListBuffer[Diagnostic]
  ): (List[RawAssetDef], List[(String, SourceRef)]) =
    val assets = ListBuffer.empty[RawAssetDef]
    val generated = ListBuffer.empty[(String, SourceRef)]

    def portsParser[$: P]: P[List[Port]] = P(portList ~ End)

    def parsePorts(text: String, source: SourceRef): Option[List[Port]] =
      parse(text, portsParser(using _)) match
        case Parsed.Success(value, _) => Some(value)
        case failure: Parsed.Failure =>
          diagnostics += Diagnostic(
            DiagnosticDomain.parsing,
            s"Invalid asset parameter list: ${failure.trace().longAggregateMsg}",
            Some(source)
          )
          None

    prelude.foreach { case (line, idx) =>
      val trimmed = line.trim
      val source = sourceAt(idx)
      trimmed match
        case assetPattern(path, name, portsText) =>
          Option(portsText) match
            case Some(text) =>
              parsePorts(text, source).foreach { ports =>
                assets += RawAssetDef(name, path, inputs = ports, templated = true)
                generated += name -> source
              }
            case None =>
              assets += RawAssetDef(name, path)
              generated += name -> source
        case other if other.startsWith("@asset") =>
          diagnostics += Diagnostic(
            DiagnosticDomain.parsing,
            "Invalid asset directive; expected '@asset <path> as <name>' or '@asset <path> as <name>(<params>)'",
            Some(source)
          )
        case _ => ()
    }

    (assets.toList, generated.toList)

  private case class CallableScan(
      structs: ListBuffer[(String, SourceRef)] = ListBuffer.empty,
      derives: ListBuffer[RawDeriveDef] = ListBuffer.empty,
      generated: ListBuffer[(String, SourceRef)] = ListBuffer.empty,
      blocks: ListBuffer[(String, SourceRef)] = ListBuffer.empty,
      builtins: ListBuffer[(String, SourceRef)] = ListBuffer.empty,
      flows: ListBuffer[(String, SourceRef)] = ListBuffer.empty,
      tests: ListBuffer[((String, String), SourceRef)] = ListBuffer.empty,
      bodyStarts: ListBuffer[((String, String), Int)] = ListBuffer.empty
  )

  /** Walks every heading line in the file and dispatches based on its prefix. Each branch records source references,
    * derived directives, body-start lines for diagnostic relocation and any nested test (`#####`) headings.
    */
  private def scanCallables(
      lines: Vector[String],
      sourceAt: Int => SourceRef,
      diagnostics: ListBuffer[Diagnostic]
  ): CallableScan =
    val scan = CallableScan()
    var idx = 0
    var currentStruct: Option[String] = None

    while idx < lines.length do
      val trimmed = lines(idx).trim
      if trimmed.startsWith("## Struct:") then
        val name = trimmed.stripPrefix("## Struct:").trim
        if name.nonEmpty then
          scan.structs += name -> sourceAt(idx)
          currentStruct = Some(name)
        idx += 1
      else if trimmed.startsWith("##") && !trimmed.startsWith("###") then
        currentStruct = None
        idx += 1
      else if trimmed.startsWith("@derives") then
        idx = handleDerives(trimmed, idx, sourceAt, currentStruct, scan, diagnostics)
      else if trimmed.startsWith("### Builtin:") then
        currentStruct = None
        idx = handleCallable(lines, idx, "### Builtin:", "Builtin", scan.builtins, scan, sourceAt, withTests = true)
      else if trimmed.startsWith("### Flow:") then
        currentStruct = None
        idx = handleCallable(lines, idx, "### Flow:", "Flow", scan.flows, scan, sourceAt, withTests = true)
      else if trimmed.startsWith("### Effect:") then
        currentStruct = None
        idx = handleCallable(lines, idx, "### Effect:", "Effect block", scan.blocks, scan, sourceAt, withTests = false)
      else if trimmed.startsWith("###") && !trimmed.startsWith("####") then
        currentStruct = None
        idx = handleCallable(lines, idx, "###", "Block", scan.blocks, scan, sourceAt, withTests = true)
      else idx += 1

    scan

  private def handleDerives(
      trimmed: String,
      idx: Int,
      sourceAt: Int => SourceRef,
      currentStruct: Option[String],
      scan: CallableScan,
      diagnostics: ListBuffer[Diagnostic]
  ): Int =
    currentStruct match
      case Some(structName) =>
        trimmed match
          case derivePattern(format, encoderName, decoderName) =>
            scan.derives += RawDeriveDef(structName, format, encoderName, Option(decoderName))
            scan.generated += encoderName -> sourceAt(idx)
            Option(decoderName).foreach(name => scan.generated += name -> sourceAt(idx))
          case _ =>
            diagnostics += Diagnostic(
              DiagnosticDomain.parsing,
              "Invalid derives directive; expected '@derives <format> as <encoder>[, <decoder>]'",
              Some(sourceAt(idx))
            )
      case None =>
        diagnostics += Diagnostic(
          DiagnosticDomain.parsing,
          "'@derives' may only appear inside a struct declaration",
          Some(sourceAt(idx))
        )
    idx + 1

  /** Records a callable heading and (when `withTests`) any nested `#####` test names. Returns the index of the first
    * line that does not belong to this callable.
    */
  private def handleCallable(
      lines: Vector[String],
      idx: Int,
      headingPrefix: String,
      ownerKind: String,
      target: ListBuffer[(String, SourceRef)],
      scan: CallableScan,
      sourceAt: Int => SourceRef,
      withTests: Boolean
  ): Int =
    val name = callableName(lines(idx).trim, headingPrefix)
    if name.isEmpty then return idx + 1

    target += name -> sourceAt(idx)
    val bodyStart = skipEffectsLines(lines, idx + 1)
    scan.bodyStarts += (ownerKind -> name) -> (bodyStart + 1)

    if !withTests then return idx + 1

    var inner = bodyStart
    while inner < lines.length && !isTopLevelCallableHeading(lines(inner).trim) do
      val innerTrim = lines(inner).trim
      if innerTrim.startsWith("#####") then
        val testName = innerTrim.stripPrefix("#####").trim
        if testName.nonEmpty then scan.tests += ((name, testName) -> sourceAt(inner))
      inner += 1
    inner

  private def skipEffectsLines(lines: Vector[String], from: Int): Int =
    var i = from
    while i < lines.length && lines(i).trim.startsWith("@effects") do i += 1
    i

  private def isTopLevelCallableHeading(trimmed: String): Boolean =
    trimmed.startsWith("###") && !trimmed.startsWith("####")

  private def callableName(trimmed: String, prefix: String): String =
    trimmed.stripPrefix(prefix).takeWhile(_ != '(').trim
