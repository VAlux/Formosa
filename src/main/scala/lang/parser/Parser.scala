package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.*
import lang.model.*
import lang.model.flow.Flow.{CallableTest, FlowBinding, FlowRegion, LoopBody, StructDef}
import lang.model.flow.{Flow, FlowExpr, FlowLiteral, FlowStmt}
import lang.model.test.{TestAssertion, TestStmt}
import lang.parser.ParserShared.*
import lang.source.SourceTemplateEngine

import java.nio.file.Path
import scala.collection.mutable.ListBuffer
import scala.util.control.NonFatal

/** Parsed source expression used in flow assignments before typed/source AST construction. */
private[lang] sealed trait RawFlowExpr

private[lang] object RawFlowExpr:
  final case class Var(name: String) extends RawFlowExpr
  final case class Literal(value: FlowLiteral) extends RawFlowExpr
  final case class Call(callee: String, args: List[RawFlowExpr]) extends RawFlowExpr
  final case class Field(target: RawFlowExpr, name: String) extends RawFlowExpr
  final case class Match(scrutinee: RawFlowExpr, cases: List[RawMatchArm], defaultBranch: Option[RawFlowExpr])
      extends RawFlowExpr
  final case class StructLiteral(fields: List[(String, RawFlowExpr)]) extends RawFlowExpr

  /** Source array literal before contextual type inference has assigned a concrete fixed-size array type. */
  final case class ArrayLiteral(items: List[RawFlowExpr]) extends RawFlowExpr

  /** Source postfix indexing operation before it is lowered into the typed flow AST. */
  final case class Index(target: RawFlowExpr, index: RawFlowExpr) extends RawFlowExpr
  final case class Do(region: RawFlowRegion) extends RawFlowExpr
  final case class IfThenElse(cond: RawFlowExpr, thenBranch: RawFlowExpr, elseBranch: RawFlowExpr) extends RawFlowExpr
  final case class Yield(expr: RawFlowExpr) extends RawFlowExpr
  final case class Recur(args: List[RawFlowExpr]) extends RawFlowExpr
  final case class Loop(bindings: List[(String, RawFlowExpr)], body: RawFlowRegion) extends RawFlowExpr

private[lang] sealed trait RawFlowStmt

private[lang] object RawFlowStmt:
  final case class Let(result: String, expr: RawFlowExpr) extends RawFlowStmt
  final case class Discard(expr: RawFlowExpr) extends RawFlowStmt

private[lang] case class RawFlowRegion(statements: List[RawFlowStmt], result: RawFlowExpr)

private[lang] case class RawMatchArm(pattern: FlowLiteral, body: RawFlowExpr)

private[lang] sealed trait RawFlowSurfaceStmt

private[lang] object RawFlowSurfaceStmt:
  final case class Bind(result: String, expr: RawFlowExpr, isMutableDecl: Boolean = false, isReassign: Boolean = false)
      extends RawFlowSurfaceStmt
  final case class While(cond: RawFlowExpr, body: List[RawFlowSurfaceStmt]) extends RawFlowSurfaceStmt

private[lang] case class RawCallableMeta(
    declaredEffects: Option[EffectSet] = None
)

private[lang] case class RawAssetDef(
    name: String,
    path: String,
    inputs: List[Port] = Nil,
    templated: Boolean = false,
    content: Option[String] = None
)

private[lang] case class RawDeriveDef(
    targetType: String,
    format: String,
    encoderName: String,
    decoderName: Option[String]
):
  def generatedNames: List[String] = encoderName :: decoderName.toList

/** Parsed legacy/source-compatible flow before normalization. */
private[lang] case class RawFlow(
    name: String,
    inputs: List[Port],
    output: Port,
    surfaceStatements: List[RawFlowSurfaceStmt],
    tests: List[CallableTest] = Nil,
    declaredEffects: Option[EffectSet] = None
)

/** Unvalidated, undesugared contents of a single parsed file. */
private[lang] case class RawProgramDef(
    structs: List[StructDef],
    blocks: List[BlockDef],
    builtins: List[BuiltinDef],
    rawFlows: List[RawFlow],
    assets: List[RawAssetDef] = Nil,
    derives: List[RawDeriveDef] = Nil,
    sources: ProgramSources = ProgramSources.empty
)

object Parser:

  /** Parses a Formosa markdown source file into a [[ProgramDef]]. */
  def parseProgramDef(src: String): Result[ProgramDef] =
    parseRaw(src).flatMap { case (_, raw) => buildProgramDef(raw) }

  /** Parses `src` into a [[RawProgramDef]] (no desugaring or type-validation) and also returns any `@import` paths
    * declared at the top of the file.
    */
  private[lang] def parseRaw(
      src: String,
      sourcePath: String = "<input>"
  ): Result[(List[ImportDirective], RawProgramDef)] =
    val normalised = if src.endsWith("\n") then src else src + "\n"
    val layout = scanSourceLayout(src, sourcePath)

    try
      parse(normalised, p => parser(using p)) match
        case Parsed.Success(value, _) =>
          if layout.diagnostics.nonEmpty then
            return Left(DiagnosticReport.fromSeq(layout.diagnostics).get)
          val structs = value.collect { case s: StructDef => s }.toList
          val blocks = value.collect { case b: BlockDef => b }.toList
          val builtins = value.collect { case b: BuiltinDef => b }.toList
          val rawFlows = value.collect { case rf: RawFlow => rf }.toList
          Right(
            (
              layout.imports,
              RawProgramDef(
                structs = structs,
                blocks = blocks,
                builtins = builtins,
                rawFlows = rawFlows,
                assets = layout.assets,
                derives = layout.derives,
                sources = layout.sources
              )
            )
          )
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

  private def parser[$: P]: P[Seq[Product]] =
    P(topLevel.rep.map(_.flatten))

  private def topLevel[$: P]: P[Option[Product]] =
    P(
      (StructParser.structDecl | BuiltinParser.builtin | BlockParser.effect | BlockParser.block | FlowParser.flow)
        .map(Some(_)) |
        skipItem.map(_ => None)
    )

  /** Tolerant skip: consumes one item that is not a block or flow heading. Handles HR separators (`---`), blank lines,
    * and any other content line.
    */
  private def skipItem[$: P]: P[Unit] =
    P("---" ~ CharsWhile(_ != '\n', 0) ~ nl | nl | anyLine)

  /** Extracts `@import` paths declared at the top of the source (before any `##`/`###` definitions). Blank lines
    * between directives are tolerated; scanning stops at the first non-blank, non-import line.
    */
  def extractImportPaths(src: String): List[String] =
    scanSourceLayout(src, "<input>").imports.map(_.path)

  private final case class SourceLayout(
      imports: List[ImportDirective],
      assets: List[RawAssetDef],
      derives: List[RawDeriveDef],
      sources: ProgramSources,
      callableBodyStartLines: Map[(String, String), Int],
      diagnostics: List[Diagnostic]
  )

  private def scanSourceLayout(src: String, sourcePath: String): SourceLayout =
    val lines = src.linesIterator.toVector

    def sourceAt(lineIdx: Int): SourceRef =
      SourceRef(path = sourcePath, line = lineIdx + 1, snippet = lines.lift(lineIdx))

    val diagnostics = ListBuffer.empty[Diagnostic]

    def portsParser[$: P]: P[List[Port]] =
      P(ParserShared.portList ~ End)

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

    def isPreludeDirective(line: String): Boolean =
      val trimmed = line.trim
      trimmed.isBlank || trimmed.startsWith("@import") || trimmed.startsWith("@asset") || trimmed.startsWith(
        "@template"
      )

    val prelude = lines.zipWithIndex
      .dropWhile { case (line, _) => line.isBlank }
      .takeWhile { case (line, _) => isPreludeDirective(line) }

    val imports = prelude
      .collect {
        case (line, idx) if line.trim.startsWith("@import") =>
          ImportDirective(line.trim.stripPrefix("@import").trim, sourceAt(idx))
      }
      .toList

    val assetPattern = raw"^@asset\s+(\S+)\s+as\s+([A-Za-z_][A-Za-z0-9_]*)(\(.*\))?\s*$$".r
    val derivePattern =
      raw"^@derives\s+([A-Za-z_][A-Za-z0-9_]*)\s+as\s+([A-Za-z_][A-Za-z0-9_]*)(?:\s*,\s*([A-Za-z_][A-Za-z0-9_]*))?\s*$$".r

    val assets = ListBuffer.empty[RawAssetDef]
    val generatedCallables = ListBuffer.empty[(String, SourceRef)]

    prelude.foreach { case (line, idx) =>
      val trimmed = line.trim
      val source = sourceAt(idx)
      trimmed match
        case assetPattern(path, name, portsText) =>
          Option(portsText) match
            case Some(text) =>
              parsePorts(text, source).foreach { ports =>
                assets += RawAssetDef(name, path, inputs = ports, templated = true)
                generatedCallables += name -> source
              }
            case None =>
              assets += RawAssetDef(name, path)
              generatedCallables += name -> source
        case other if other.startsWith("@asset") =>
          diagnostics += Diagnostic(
            DiagnosticDomain.parsing,
            "Invalid asset directive; expected '@asset <path> as <name>' or '@asset <path> as <name>(<params>)'",
            Some(source)
          )
        case other if other.startsWith("@template") =>
          diagnostics += Diagnostic(
            DiagnosticDomain.parsing,
            "Invalid directive; use '@asset <path> as <name>' or '@asset <path> as <name>(<params>)'",
            Some(source)
          )
        case _ => ()
    }

    val structs = ListBuffer.empty[(String, SourceRef)]
    val derives = ListBuffer.empty[RawDeriveDef]
    val blocks = ListBuffer.empty[(String, SourceRef)]
    val builtins = ListBuffer.empty[(String, SourceRef)]
    val flows = ListBuffer.empty[(String, SourceRef)]
    val tests = ListBuffer.empty[((String, String), SourceRef)]
    val bodyStarts = ListBuffer.empty[((String, String), Int)]

    def isTopLevelCallableHeading(trimmed: String): Boolean =
      trimmed.startsWith("###") && !trimmed.startsWith("####")

    def callableName(trimmed: String, prefix: String): String =
      trimmed.stripPrefix(prefix).takeWhile(_ != '(').trim

    var idx = 0
    var currentStruct: Option[String] = None
    while idx < lines.length do
      val trimmed = lines(idx).trim
      if trimmed.startsWith("## Struct:") then
        val name = trimmed.stripPrefix("## Struct:").trim
        if name.nonEmpty then
          structs += name -> sourceAt(idx)
          currentStruct = Some(name)
        idx += 1
      else if trimmed.startsWith("##") && !trimmed.startsWith("###") then
        currentStruct = None
        idx += 1
      else if trimmed.startsWith("@derives") then
        currentStruct match
          case Some(structName) =>
            trimmed match
              case derivePattern(format, encoderName, decoderName) =>
                derives += RawDeriveDef(structName, format, encoderName, Option(decoderName))
                generatedCallables += encoderName -> sourceAt(idx)
                Option(decoderName).foreach(name => generatedCallables += name -> sourceAt(idx))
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
        idx += 1
      else if trimmed.startsWith("### Builtin:") then
        currentStruct = None
        val name = callableName(trimmed, "### Builtin:")
        if name.nonEmpty then
          builtins += name -> sourceAt(idx)
          var bodyStart = idx + 1
          while bodyStart < lines.length && lines(bodyStart).trim.startsWith("@effects") do bodyStart += 1
          bodyStarts += ("Builtin" -> name) -> (bodyStart + 1)
          var inner = bodyStart
          while inner < lines.length && !isTopLevelCallableHeading(lines(inner).trim) do
            val innerTrim = lines(inner).trim
            if innerTrim.startsWith("#####") then
              val testName = innerTrim.stripPrefix("#####").trim
              if testName.nonEmpty then tests += ((name, testName) -> sourceAt(inner))
            inner += 1
          idx = inner
        else idx += 1
      else if trimmed.startsWith("### Flow:") then
        currentStruct = None
        val name = callableName(trimmed, "### Flow:")
        if name.nonEmpty then
          flows += name -> sourceAt(idx)
          var bodyStart = idx + 1
          while bodyStart < lines.length && lines(bodyStart).trim.startsWith("@effects") do bodyStart += 1
          bodyStarts += ("Flow" -> name) -> (bodyStart + 1)
          var inner = bodyStart
          while inner < lines.length && !isTopLevelCallableHeading(lines(inner).trim) do
            val innerTrim = lines(inner).trim
            if innerTrim.startsWith("#####") then
              val testName = innerTrim.stripPrefix("#####").trim
              if testName.nonEmpty then tests += ((name, testName) -> sourceAt(inner))
            inner += 1
          idx = inner
        else idx += 1
      else if trimmed.startsWith("### Effect:") then
        currentStruct = None
        val name = callableName(trimmed, "### Effect:")
        if name.nonEmpty then
          blocks += name -> sourceAt(idx)
          var bodyStart = idx + 1
          while bodyStart < lines.length && lines(bodyStart).trim.startsWith("@effects") do bodyStart += 1
          bodyStarts += ("Effect block" -> name) -> (bodyStart + 1)
        idx += 1
      else if trimmed.startsWith("###") && !trimmed.startsWith("####") then
        currentStruct = None
        val name = callableName(trimmed, "###")
        if name.nonEmpty then
          blocks += name -> sourceAt(idx)
          var bodyStart = idx + 1
          while bodyStart < lines.length && lines(bodyStart).trim.startsWith("@effects") do bodyStart += 1
          bodyStarts += ("Block" -> name) -> (bodyStart + 1)
          var inner = bodyStart
          while inner < lines.length && !isTopLevelCallableHeading(lines(inner).trim) do
            val innerTrim = lines(inner).trim
            if innerTrim.startsWith("#####") then
              val testName = innerTrim.stripPrefix("#####").trim
              if testName.nonEmpty then tests += ((name, testName) -> sourceAt(inner))
            inner += 1
          idx = inner
        else idx += 1
      else idx += 1

    SourceLayout(
      imports = imports,
      assets = assets.toList,
      derives = derives.toList,
      sources = ProgramSources(
        structs = structs.toMap,
        blocks = blocks.toMap,
        builtins = builtins.toMap,
        generatedCallables = generatedCallables.toMap,
        flows = flows.toMap,
        tests = tests.toMap
      ),
      callableBodyStartLines = bodyStarts.toMap,
      diagnostics = diagnostics.toList
    )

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
        val source =
          layout.callableBodyStartLines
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

  private def collectExprCallees(expr: FlowExpr): Set[String] = expr match
    case FlowExpr.Var(_) | FlowExpr.Literal(_) => Set.empty
    case FlowExpr.StructLiteral(fields) =>
      fields.flatMap { case (_, value) => collectExprCallees(value) }.toSet
    case FlowExpr.ArrayLiteral(items) =>
      items.flatMap(collectExprCallees).toSet
    case FlowExpr.Field(target, _) =>
      collectExprCallees(target)
    case FlowExpr.Index(target, index) =>
      collectExprCallees(target) ++ collectExprCallees(index)
    case FlowExpr.Call(_, calleeName, args) =>
      Set(calleeName) ++ args.flatMap(collectExprCallees)
    case FlowExpr.Do(region) =>
      region.statements.flatMap(collectStmtCallees).toSet ++ collectExprCallees(region.result)
    case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
      collectExprCallees(cond) ++ collectExprCallees(thenBranch) ++ collectExprCallees(elseBranch)
    case FlowExpr.Match(scrutinee, cases, defaultBranch, _) =>
      collectExprCallees(scrutinee) ++
        cases.flatMap(arm => collectExprCallees(arm.body)).toSet ++
        defaultBranch.toSet.flatMap(collectExprCallees)
    case FlowExpr.Yield(value) =>
      collectExprCallees(value)
    case FlowExpr.Recur(args) =>
      args.flatMap(collectExprCallees).toSet
    case FlowExpr.Loop(bindings, body) =>
      bindings.flatMap(binding => collectExprCallees(binding.initialValue)).toSet ++
        body.statements.flatMap(collectStmtCallees).toSet ++
        collectExprCallees(body.result)

  def collectStmtCallees(stmt: FlowStmt): Set[String] = stmt match
    case FlowStmt.Let(FlowBinding(_, expr)) => collectExprCallees(expr)
    case FlowStmt.Discard(expr)             => collectExprCallees(expr)

  def collectTestCallees(test: CallableTest): Set[String] =
    test.statements.flatMap {
      case TestStmt.Flow(stmt) => collectStmtCallees(stmt)
      case TestStmt.Expect(TestAssertion.Bool(expr), _) =>
        collectExprCallees(expr)
      case TestStmt.Expect(TestAssertion.Compare(lhs, _, rhs), _) =>
        collectExprCallees(lhs) ++ collectExprCallees(rhs)
    }.toSet

  /** Validates and desugars a [[RawProgramDef]] into a [[ProgramDef]].
    *
    * Called once on the fully-merged raw data so that cross-file references (blocks and flows from imported files) are
    * in scope during flow desugaring.
    */
  private[lang] def buildProgramDef(raw: RawProgramDef): Result[ProgramDef] =
    val RawProgramDef(structs, blocks, builtins, rawFlows, assets, derives, sources) = raw
    val diagnostics = ListBuffer.empty[Diagnostic]

    def blockSource(name: String): Option[SourceRef] = sources.blocks.get(name)
    def builtinSource(name: String): Option[SourceRef] = sources.builtins.get(name)
    def generatedSource(name: String): Option[SourceRef] = sources.generatedCallables.get(name)
    def flowSource(name: String): Option[SourceRef] = sources.flows.get(name)
    def structSource(name: String): Option[SourceRef] = sources.structs.get(name)

    def add(
        domain: DiagnosticDomain,
        message: String,
        source: Option[SourceRef] = None,
        details: Vector[DiagnosticDetail] = Vector.empty
    ): Unit =
      diagnostics += Diagnostic(domain, message, source, details)

    structs.foldLeft(Set.empty[String]) { (knownSoFar, structDef) =>
      structDef.fields.foreach { field =>
        if !FormosaType.isKnownType(field.tpe, knownSoFar) then
          add(
            DiagnosticDomain.parsing,
            s"Unknown type '${field.tpe}' in struct '${structDef.name}.${field.name}'",
            structSource(structDef.name)
          )
      }
      knownSoFar + structDef.name
    }

    val structNames = structs.map(_.name).toSet
    val structMap = structs.map(s => s.name -> s).toMap

    def deriveSource(derive: RawDeriveDef): Option[SourceRef] =
      generatedSource(derive.encoderName).orElse(derive.decoderName.flatMap(generatedSource))

    def deriveLabel(format: DeriveFormat): String =
      s"${format.token.toUpperCase} derive"

    val supportedDerives = derives.flatMap(derive => DeriveFormat.byToken(derive.format).map(derive -> _))

    derives.foreach { derive =>
      if DeriveFormat.byToken(derive.format).isEmpty then
        add(
          DiagnosticDomain.parsing,
          s"Unsupported derive format '${derive.format}'; supported formats: ${DeriveFormat.supportedTokens}",
          deriveSource(derive)
        )
    }

    val generatedDeriveResultStructs = supportedDerives.flatMap { case (derive, format) =>
      derive.decoderName.map { _ =>
        StructDef(
          format.resultTypeName(derive.targetType),
          List(
            FieldDef("ok", FormosaType.Bool),
            FieldDef("value", FormosaType.Named(derive.targetType)),
            FieldDef("error", FormosaType.String)
          )
        )
      }
    }
    val allStructs = structs ++ generatedDeriveResultStructs
    val allStructNames = allStructs.map(_.name).toSet
    val allStructMap = allStructs.map(s => s.name -> s).toMap

    val generatedCallables =
      assets.flatMap { asset =>
        asset.inputs.foreach { port =>
          if port.tpe == FormosaType.Unit then
            add(
              DiagnosticDomain.parsing,
              s"'unit' is not a valid input type in asset '${asset.name}.${port.name}'",
              generatedSource(asset.name)
            )
          if !FormosaType.isKnownType(port.tpe, allStructNames) then
            add(
              DiagnosticDomain.parsing,
              s"Unknown type '${port.tpe}' in asset '${asset.name}'",
              generatedSource(asset.name)
            )
        }
        asset.content match
          case Some(content) =>
            Some(GeneratedCallableDef.Asset(asset.name, asset.path, content, asset.inputs, asset.templated))
          case None =>
            add(
              DiagnosticDomain.parsing,
              s"Asset '${asset.name}' cannot be loaded when parsing source text without a file path",
              generatedSource(asset.name)
            )
            None
      } ++ supportedDerives.flatMap { case (derive, format) =>
        val resultName = format.resultTypeName(derive.targetType)
        if !structMap.contains(derive.targetType) then
          add(
            DiagnosticDomain.parsing,
            s"${deriveLabel(format)} target '${derive.targetType}' must be a known struct",
            deriveSource(derive)
          )
          Nil
        else
          GeneratedCallableDef.DerivedEncoder(derive.encoderName, derive.targetType, format) ::
            derive.decoderName.toList.map(name =>
              GeneratedCallableDef.DerivedDecoder(name, derive.targetType, resultName, format)
            )
    }

    supportedDerives.foreach { case (derive, format) =>
      val resultName = format.resultTypeName(derive.targetType)
      if derive.decoderName.nonEmpty && structMap.contains(resultName) then
        add(
          DiagnosticDomain.parsing,
          s"${deriveLabel(format)} result struct '$resultName' conflicts with an existing struct",
          deriveSource(derive)
        )
      if derive.decoderName.contains(derive.encoderName) then
        add(
          DiagnosticDomain.parsing,
          s"${deriveLabel(format)} generated names must be distinct: '${derive.encoderName}'",
          generatedSource(derive.encoderName)
        )
    }

    val generatedNames = assets.map(_.name) ++ derives.flatMap(_.generatedNames)
    val userCallableNames = blocks.map(_.name).toSet ++ builtins.map(_.name).toSet ++ rawFlows.map(_.name).toSet
    generatedNames.groupBy(identity).foreach { case (name, occurrences) =>
      if occurrences.size > 1 then
        add(DiagnosticDomain.parsing, s"Generated callable '$name' is defined more than once", generatedSource(name))
    }
    generatedNames.foreach { name =>
      if userCallableNames.contains(name) then
        add(
          DiagnosticDomain.parsing,
          s"Generated callable '$name' conflicts with an existing block, builtin, or flow",
          generatedSource(name)
        )
      if structMap.contains(name) then
        add(
          DiagnosticDomain.parsing,
          s"Generated callable '$name' conflicts with an existing struct",
          generatedSource(name)
        )
    }
    val deriveResultNames = supportedDerives.flatMap { case (derive, format) =>
      derive.decoderName.map(_ => format.resultTypeName(derive.targetType))
    }
    deriveResultNames.groupBy(identity).foreach { case (name, occurrences) =>
      if occurrences.size > 1 then
        add(DiagnosticDomain.parsing, s"Derived result struct '$name' is defined more than once")
    }
    deriveResultNames.foreach { name =>
      if userCallableNames.contains(name) || generatedNames.contains(name) then
        add(
          DiagnosticDomain.parsing,
          s"Derived result struct '$name' conflicts with an existing callable or generated name"
        )
    }

    def rejectBytesInBlockSignature(block: BlockDef): Unit =
      block.inputs.foreach { port =>
        if FormosaType.containsBytes(port.tpe, allStructMap) then
          add(
            DiagnosticDomain.parsing,
            s"Block '${block.name}' cannot use 'bytes' in input '${port.name}' in V1",
            blockSource(block.name)
          )
      }
      if FormosaType.containsBytes(block.output.tpe, allStructMap) then
        add(
          DiagnosticDomain.parsing,
          s"Block '${block.name}' cannot use 'bytes' in output '${block.output.name}' in V1",
          blockSource(block.name)
        )

    blocks.foreach { block =>
      rejectBytesInBlockSignature(block)
      block.inputs.foreach { port =>
        if port.tpe == FormosaType.Unit then
          add(
            DiagnosticDomain.parsing,
            s"'unit' is not a valid input type in block '${block.name}.${port.name}'",
            blockSource(block.name)
          )
        if !FormosaType.isKnownType(port.tpe, allStructNames) then
          add(DiagnosticDomain.parsing, s"Unknown type '${port.tpe}' in block '${block.name}'", blockSource(block.name))
      }
      if !FormosaType.isKnownType(block.output.tpe, allStructNames) then
        add(
          DiagnosticDomain.parsing,
          s"Unknown type '${block.output.tpe}' in block '${block.name}'",
          blockSource(block.name)
        )
      try PromptInterpolation.validateBlock(block, structs)
      catch
        case NonFatal(error) =>
          add(
            DiagnosticDomain.parsing,
            Option(error.getMessage).getOrElse("Invalid prompt interpolation"),
            blockSource(block.name)
          )
    }

    builtins.foreach { builtin =>
      builtin.inputs.foreach { port =>
        if port.tpe == FormosaType.Unit then
          add(
            DiagnosticDomain.parsing,
            s"'unit' is not a valid input type in builtin '${builtin.name}.${port.name}'",
            builtinSource(builtin.name)
          )
        if !FormosaType.isKnownType(port.tpe, allStructNames) then
          add(
            DiagnosticDomain.parsing,
            s"Unknown type '${port.tpe}' in builtin '${builtin.name}'",
            builtinSource(builtin.name)
          )
      }
      if !FormosaType.isKnownType(builtin.output.tpe, allStructNames) then
        add(
          DiagnosticDomain.parsing,
          s"Unknown type '${builtin.output.tpe}' in builtin '${builtin.name}'",
          builtinSource(builtin.name)
        )
      if builtin.declaredEffects.isEmpty then
        add(
          DiagnosticDomain.parsing,
          s"Builtin '${builtin.name}' must declare non-empty @effects",
          builtinSource(builtin.name)
        )
    }

    val blocksWithEffects = blocks.map { block =>
      if block.isEffect && block.declaredEffects.forall(_.isEmpty) then
        add(DiagnosticDomain.parsing, s"Effect block '${block.name}' must declare @effects", blockSource(block.name))
      if !block.isEffect && block.declaredEffects.exists(_.nonEmpty) then
        add(
          DiagnosticDomain.parsing,
          s"Pure block '${block.name}' cannot declare @effects; use '### Effect:' or a future builtin instead",
          blockSource(block.name)
        )
      val inferredEffects =
        if block.isEffect then block.declaredEffects.getOrElse(EffectSet.empty)
        else EffectSet.empty
      if block.declaredEffects.exists(_ != inferredEffects) then
        add(
          DiagnosticDomain.parsing,
          s"Block '${block.name}' declared @effects {${block.declaredEffects.map(EffectSet.render).getOrElse("")}} do not match inferred effects {${EffectSet
              .render(inferredEffects)}}",
          blockSource(block.name)
        )
      block.copy(inferredEffects = inferredEffects)
    }

    val blockMap = blocksWithEffects.map(block => block.name -> block).toMap
    val builtinMap = builtins.map(builtin => builtin.name -> builtin).toMap
    val generatedMap = generatedCallables.map(generated => generated.name -> generated).toMap

    generatedCallables.foreach {
      case asset: GeneratedCallableDef.Asset if asset.templated =>
        SourceTemplateEngine.validateAsset(asset, allStructs).foreach { message =>
          add(DiagnosticDomain.parsing, message, generatedSource(asset.name))
        }
      case _ => ()
    }

    val flows = rawFlows.flatMap { rawFlow =>
      try Some(FlowParser.toFlowSource(rawFlow))
      catch
        case NonFatal(error) =>
          add(DiagnosticDomain.parsing, Option(error.getMessage).getOrElse("Invalid flow"), flowSource(rawFlow.name))
          None
    }

    def flowDiagnostic(flowName: String, message: String): Diagnostic =
      Diagnostic(DiagnosticDomain.parsing, message, flowSource(flowName))

    def validateExpr(
        expr: FlowExpr,
        flowName: String,
        visibleFlows: Set[String],
        insideLoop: Boolean = false
    ): Vector[Diagnostic] =
      expr match
        case FlowExpr.Var(_) | FlowExpr.Literal(_) => Vector.empty
        case FlowExpr.StructLiteral(fields) =>
          fields.toVector.flatMap { case (_, value) => validateExpr(value, flowName, visibleFlows, insideLoop) }
        case FlowExpr.ArrayLiteral(items) =>
          items.toVector.flatMap(validateExpr(_, flowName, visibleFlows, insideLoop))
        case FlowExpr.Field(target, _) =>
          validateExpr(target, flowName, visibleFlows, insideLoop)
        case FlowExpr.Index(target, index) =>
          validateExpr(target, flowName, visibleFlows, insideLoop) ++
            validateExpr(index, flowName, visibleFlows, insideLoop)
        case FlowExpr.Call(_, calleeName, args) =>
          val callErrors =
            if calleeName.equalsIgnoreCase("Main") then
              Vector(flowDiagnostic(flowName, s"Flow 'Main' cannot be called from flow '$flowName'"))
            else if !blockMap.contains(calleeName) && !builtinMap.contains(calleeName) && !generatedMap.contains(
                calleeName
              ) && !visibleFlows.contains(calleeName)
            then
              Vector(
                flowDiagnostic(
                  flowName,
                  s"Unknown block, builtin, generated callable, or flow '$calleeName' referenced in flow '$flowName'"
                )
              )
            else Vector.empty
          callErrors ++ args.toVector.flatMap(validateExpr(_, flowName, visibleFlows, insideLoop))
        case FlowExpr.Do(region) =>
          region.statements.toVector.flatMap {
            case FlowStmt.Let(FlowBinding(_, value)) => validateExpr(value, flowName, visibleFlows, insideLoop)
            case FlowStmt.Discard(value)             => validateExpr(value, flowName, visibleFlows, insideLoop)
          } ++ validateExpr(region.result, flowName, visibleFlows, insideLoop)
        case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
          validateExpr(cond, flowName, visibleFlows, insideLoop) ++
            validateExpr(thenBranch, flowName, visibleFlows, insideLoop) ++
            validateExpr(elseBranch, flowName, visibleFlows, insideLoop)
        case FlowExpr.Match(scrutinee, cases, defaultBranch, _) =>
          validateExpr(scrutinee, flowName, visibleFlows, insideLoop) ++
            cases.toVector.flatMap(arm => validateExpr(arm.body, flowName, visibleFlows, insideLoop)) ++
            defaultBranch.toVector.flatMap(validateExpr(_, flowName, visibleFlows, insideLoop))
        case FlowExpr.Yield(value) =>
          val yieldErrors =
            if !insideLoop then
              Vector(flowDiagnostic(flowName, s"'yield' may only appear inside loop bodies in flow '$flowName'"))
            else Vector.empty
          yieldErrors ++ validateExpr(value, flowName, visibleFlows, insideLoop = true)
        case FlowExpr.Recur(args) =>
          val recurErrors =
            if !insideLoop then
              Vector(flowDiagnostic(flowName, s"'recur' may only appear inside loop bodies in flow '$flowName'"))
            else Vector.empty
          recurErrors ++ args.toVector.flatMap(validateExpr(_, flowName, visibleFlows, insideLoop = true))
        case FlowExpr.Loop(bindings, body) =>
          def validateLoopControl(expr: FlowExpr): Vector[Diagnostic] = expr match
            case FlowExpr.Yield(value) =>
              validateExpr(value, flowName, visibleFlows, insideLoop = true)
            case FlowExpr.Recur(args) =>
              val arityErrors =
                if args.length != bindings.length then
                  Vector(
                    flowDiagnostic(
                      flowName,
                      s"'recur' in flow '$flowName' expects ${bindings.length} argument(s) to match loop-carried bindings, got ${args.length}"
                    )
                  )
                else Vector.empty
              arityErrors ++ args.toVector.flatMap(validateExpr(_, flowName, visibleFlows, insideLoop = true))
            case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
              validateExpr(cond, flowName, visibleFlows, insideLoop = true) ++
                validateLoopControl(thenBranch) ++
                validateLoopControl(elseBranch)
            case FlowExpr.Do(region) =>
              region.statements.toVector.flatMap {
                case FlowStmt.Let(FlowBinding(_, value)) =>
                  validateExpr(value, flowName, visibleFlows, insideLoop = true)
                case FlowStmt.Discard(value) => validateExpr(value, flowName, visibleFlows, insideLoop = true)
              } ++ validateLoopControl(region.result)
            case other =>
              Vector(
                flowDiagnostic(
                  flowName,
                  s"Loop body in flow '$flowName' must terminate with yield/recur (optionally through if/do), found '$other'"
                )
              )

          bindings.toVector.flatMap(binding => validateExpr(binding.initialValue, flowName, visibleFlows)) ++
            body.statements.toVector.flatMap {
              case FlowStmt.Let(FlowBinding(_, value)) => validateExpr(value, flowName, visibleFlows, insideLoop = true)
              case FlowStmt.Discard(value)             => validateExpr(value, flowName, visibleFlows, insideLoop = true)
            } ++ validateLoopControl(body.result)

    flows.foldLeft(Set.empty[String]) { (visible, flow) =>
      diagnostics ++= flow.statements.toVector.flatMap {
        case FlowStmt.Let(FlowBinding(_, expr)) => validateExpr(expr, flow.name, visible)
        case FlowStmt.Discard(expr)             => validateExpr(expr, flow.name, visible)
      }
      visible + flow.name
    }

    def inferExprEffects(expr: FlowExpr, visibleFlowEffects: Map[String, EffectSet]): EffectSet = expr match
      case FlowExpr.Var(_) | FlowExpr.Literal(_) => EffectSet.empty
      case FlowExpr.StructLiteral(fields) =>
        fields.foldLeft(EffectSet.empty) { case (acc, (_, value)) =>
          acc ++ inferExprEffects(value, visibleFlowEffects)
        }
      case FlowExpr.ArrayLiteral(items) =>
        items.foldLeft(EffectSet.empty)((acc, item) => acc ++ inferExprEffects(item, visibleFlowEffects))
      case FlowExpr.Field(target, _) =>
        inferExprEffects(target, visibleFlowEffects)
      case FlowExpr.Index(target, index) =>
        inferExprEffects(target, visibleFlowEffects) ++ inferExprEffects(index, visibleFlowEffects)
      case FlowExpr.Call(_, calleeName, args) =>
        val calleeEffects =
          blockMap
            .get(calleeName)
            .map(_.effectiveEffects)
            .orElse(builtinMap.get(calleeName).map(_.effectiveEffects))
            .orElse(visibleFlowEffects.get(calleeName))
            .getOrElse(EffectSet.empty)
        args.foldLeft(calleeEffects)((acc, arg) => acc ++ inferExprEffects(arg, visibleFlowEffects))
      case FlowExpr.Do(region) =>
        inferRegionEffects(region, visibleFlowEffects)
      case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
        inferExprEffects(cond, visibleFlowEffects) ++
          inferExprEffects(thenBranch, visibleFlowEffects) ++
          inferExprEffects(elseBranch, visibleFlowEffects)
      case FlowExpr.Match(scrutinee, cases, defaultBranch, _) =>
        inferExprEffects(scrutinee, visibleFlowEffects) ++
          cases.foldLeft(EffectSet.empty)((acc, arm) => acc ++ inferExprEffects(arm.body, visibleFlowEffects)) ++
          defaultBranch.fold(EffectSet.empty)(inferExprEffects(_, visibleFlowEffects))
      case FlowExpr.Yield(value) =>
        inferExprEffects(value, visibleFlowEffects)
      case FlowExpr.Recur(args) =>
        args.foldLeft(EffectSet.empty)((acc, arg) => acc ++ inferExprEffects(arg, visibleFlowEffects))
      case FlowExpr.Loop(bindings, body) =>
        bindings.foldLeft(inferLoopBodyEffects(body, visibleFlowEffects)) { (acc, binding) =>
          acc ++ inferExprEffects(binding.initialValue, visibleFlowEffects)
        }

    def inferStmtEffects(stmt: FlowStmt, visibleFlowEffects: Map[String, EffectSet]): EffectSet = stmt match
      case FlowStmt.Let(FlowBinding(_, expr)) => inferExprEffects(expr, visibleFlowEffects)
      case FlowStmt.Discard(expr)             => inferExprEffects(expr, visibleFlowEffects)

    def inferRegionEffects(region: FlowRegion, visibleFlowEffects: Map[String, EffectSet]): EffectSet =
      region.statements.foldLeft(inferExprEffects(region.result, visibleFlowEffects)) { (acc, stmt) =>
        acc ++ inferStmtEffects(stmt, visibleFlowEffects)
      }

    def inferLoopBodyEffects(body: LoopBody, visibleFlowEffects: Map[String, EffectSet]): EffectSet =
      body.statements.foldLeft(inferExprEffects(body.result, visibleFlowEffects)) { (acc, stmt) =>
        acc ++ inferStmtEffects(stmt, visibleFlowEffects)
      }

    val flowsWithEffects = flows
      .foldLeft((List.empty[Flow], Map.empty[String, EffectSet])) { case ((acc, visible), flow) =>
        val inferredEffects = flow.statements.foldLeft(EffectSet.empty) { (effects, stmt) =>
          effects ++ inferStmtEffects(stmt, visible)
        }
        flow.declaredEffects.foreach { declared =>
          if inferredEffects != declared then
            add(
              DiagnosticDomain.parsing,
              s"Flow '${flow.name}' declared @effects {${EffectSet
                  .render(declared)}} do not match inferred effects {${EffectSet.render(inferredEffects)}}",
              flowSource(flow.name)
            )
        }
        val enrichedFlow = flow.copy(inferredEffects = inferredEffects)
        (acc :+ enrichedFlow, visible + (flow.name -> enrichedFlow.effectiveEffects))
      }
      ._1

    blocksWithEffects.foreach { block =>
      if block.tests.nonEmpty && block.effectiveEffects.nonEmpty then
        add(
          DiagnosticDomain.parsing,
          s"Block '${block.name}' is effectful and cannot define #### Tests in V1",
          blockSource(block.name)
        )
      if block.tests.nonEmpty && (block.inputs.exists(port =>
          FormosaType.containsBytes(port.tpe, allStructMap)
        ) || FormosaType
          .containsBytes(block.output.tpe, allStructMap))
      then
        add(
          DiagnosticDomain.parsing,
          s"Block '${block.name}' tests do not support 'bytes' in V1",
          blockSource(block.name)
        )
      block.tests.foreach { test =>
        val callees = collectTestCallees(test)
        val invalid = callees.filter(_ != block.name)
        if invalid.nonEmpty then
          add(
            DiagnosticDomain.parsing,
            s"Block test '${test.name}' may only call the enclosing block '${block.name}', found: ${invalid.toList.sorted
                .mkString(", ")}",
            sources.tests.get(block.name -> test.name).orElse(blockSource(block.name))
          )
      }
    }

    flowsWithEffects.foreach { flow =>
      if flow.tests.nonEmpty && flow.effectiveEffects.nonEmpty then
        add(
          DiagnosticDomain.parsing,
          s"Flow '${flow.name}' is effectful and cannot define #### Tests in V1",
          flowSource(flow.name)
        )
    }

    val orderedFlows = flowsWithEffects.flatMap { flow =>
      FlowNormalizer.normalize(flow, flowSource(flow.name)) match
        case Right(orderedFlow) => Some(orderedFlow)
        case Left(report) =>
          diagnostics ++= report.diagnostics
          None
    }

    flowsWithEffects.foreach { f =>
      f.inputs.foreach { p =>
        if p.tpe == FormosaType.Unit then
          add(
            DiagnosticDomain.parsing,
            s"'unit' is not a valid input type in flow '${f.name}.${p.name}'",
            flowSource(f.name)
          )
        if !FormosaType.isKnownType(p.tpe, allStructNames) then
          add(DiagnosticDomain.parsing, s"Unknown type '${p.tpe}' in flow '${f.name}'", flowSource(f.name))
      }
      List(f.output).foreach { p =>
        if !FormosaType.isKnownType(p.tpe, allStructNames) then
          add(DiagnosticDomain.parsing, s"Unknown type '${p.tpe}' in flow '${f.name}'", flowSource(f.name))
      }
    }

    Result.fromDiagnostics(
      diagnostics.toList,
      ProgramDef(allStructs, blocksWithEffects, builtins, generatedCallables, flowsWithEffects, orderedFlows, sources)
    )

  def parseProgramDef(file: Path): Result[ProgramDef] =
    ImportResolver.load(file.toAbsolutePath.normalize())
