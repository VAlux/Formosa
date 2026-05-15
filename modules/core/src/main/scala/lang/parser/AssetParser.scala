package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.model.*
import lang.parser.CallableParserSupport.{callableMetadata, callableSectionText}
import lang.parser.ParserKit.*

/** Parser for `### Asset:` and `### StaticAsset:` block headings.
  *
  * Asset blocks declare an external file to be (optionally LLM-)generated. They share a heading shape and a set of
  * `@content-type`/`@path` directives but differ in body shape:
  *
  *   - `Asset` blocks carry a prompt-template description for LLM-driven generation.
  *   - `StaticAsset` blocks carry a single fenced code block whose content is emitted verbatim.
  */
private[lang] object AssetParser:

  private val contentTypePattern = raw"^\s*@content-type\s+(\S.*?)\s*$$".r
  private val pathPattern = raw"^\s*@path\s+(\S.*?)\s*$$".r
  private val fenceOpenPattern = raw"^\s*```([A-Za-z0-9_+\-]*)\s*$$".r
  private val fenceClosePattern = raw"^\s*```\s*$$".r

  /** LLM-driven asset block: `### Asset: name(params) -> [name:]string`. */
  def assetBlock[$: P]: P[BlockDef] = assetBlockOf(prefix = "", kind = AssetKind.Llm)

  /** Static fenced-body asset block: `### StaticAsset: name() -> [name:]string`. */
  def staticAssetBlock[$: P]: P[BlockDef] = assetBlockOf(prefix = "Static", kind = AssetKind.Static)

  /** Distinguishes the two flavours of asset block. The two share heading shape, content-type/path directives and
    * the output type constraint, so we factor everything that differs into this small ADT.
    */
  private enum AssetKind:
    case Llm, Static

  private def displayName(kind: AssetKind): String = kind match
    case AssetKind.Llm    => "Asset block"
    case AssetKind.Static => "StaticAsset block"

  /** Heading + body parser shared by both asset flavours. The `prefix` is prepended to `"Asset:"` to recognise the
    * heading; `kind` selects the body validator / lowering used at the end.
    */
  private def assetBlockOf(prefix: String, kind: AssetKind)[$: P]: P[BlockDef] =
    P(
      for
        header <- assetHeading(prefix)
        meta <- callableMetadata
        section <- callableSectionText
      yield buildBlock(header, meta, section, kind)
    )

  private def buildBlock(
      header: AssetHeading,
      meta: RawCallableMeta,
      section: String,
      kind: AssetKind
  ): BlockDef =
    val AssetHeading(name, inputs, output) = header
    val label = displayName(kind)

    if kind == AssetKind.Static && inputs.nonEmpty then
      sys.error(
        s"$label '$name' must declare an empty parameter list in V1, got (${inputs.map(p => s"${p.name}: ${p.tpe.render}").mkString(", ")})"
      )
    if output.tpe != FormosaType.String then
      sys.error(s"$label '$name' must declare output type 'string', got '${output.tpe.render}'")

    val directives = extractAssetDirectives(name, section, label)
    val contentType = resolveContentType(name, directives.mime, label)
    val outputPath = directives.path.getOrElse("")

    kind match
      case AssetKind.Llm =>
        val (desc, _) = TestParser.parseCallableSection("Asset block", name, directives.body, allowTests = false)
        val promptTemplate =
          try PromptTemplate.parse(desc)
          catch
            case e: RuntimeException =>
              sys.error(s"$label '$name' has invalid prompt interpolation: ${e.getMessage}")
        BlockDef(
          name = name,
          inputs = inputs,
          output = output,
          description = desc,
          tests = Nil,
          promptTemplate = promptTemplate,
          declaredEffects = meta.declaredEffects,
          kind = BlockKind.Asset(contentType, outputPath)
        )

      case AssetKind.Static =>
        val content = extractFencedBody(name, directives.body, contentType)
        BlockDef(
          name = name,
          inputs = Nil,
          output = output,
          description = "",
          tests = Nil,
          promptTemplate = PromptTemplate.empty,
          declaredEffects = meta.declaredEffects,
          kind = BlockKind.StaticAsset(contentType, outputPath, content)
        )

  /** Parses `### {prefix}Asset: name(params)[ -> [name:]type]`. Output port is implied as `body: string` when
    * omitted.
    */
  private def assetHeading(prefix: String)[$: P]: P[AssetHeading] =
    P(
      "###" ~ ws.rep(1) ~ s"${prefix}Asset:" ~ ws.rep(1) ~ ident ~ ws.rep ~
        portList ~ ws.rep ~ ("->" ~ ws.rep ~ outputSpec).? ~
        CharsWhile(_ != '\n', 0) ~ nl
    ).map { case (name, inputs, outputOpt) =>
      val (optOutName, tpe) = outputOpt.getOrElse((Some("body"), FormosaType.String))
      AssetHeading(name, inputs, Port(optOutName.getOrElse("body"), tpe))
    }

  /** Captured directives + the section text with the directive lines stripped out. */
  private case class AssetDirectives(mime: Option[String], path: Option[String], body: String)

  /** Scans `section` once, collecting `@content-type` and `@path` directives and rejecting duplicates. The rest of
    * the section is returned verbatim (joined by `\n`) for the body-specific parser to consume.
    */
  private def extractAssetDirectives(name: String, section: String, label: String): AssetDirectives =
    val kept = scala.collection.mutable.ArrayBuffer.empty[String]
    var mime: Option[String] = None
    var path: Option[String] = None

    section.split("\n", -1).foreach {
      case contentTypePattern(value) =>
        if mime.nonEmpty then sys.error(s"$label '$name' declares '@content-type' more than once")
        mime = Some(value)
      case pathPattern(value) =>
        if path.nonEmpty then sys.error(s"$label '$name' declares '@path' more than once")
        val normalized = value.trim
        validateAssetPath(name, normalized, label)
        path = Some(normalized)
      case other => kept += other
    }
    AssetDirectives(mime, path, kept.mkString("\n"))

  private def resolveContentType(name: String, mime: Option[String], label: String): AssetContentType =
    val raw = mime.getOrElse(sys.error(s"$label '$name' is missing required '@content-type' directive"))
    AssetContentType
      .fromMime(raw)
      .getOrElse(
        sys.error(
          s"$label '$name' declares unsupported content type '$raw'. " +
            s"Supported: ${AssetContentType.supportedMimes.mkString(", ")}"
        )
      )

  private def validateAssetPath(name: String, value: String, label: String): Unit =
    if value.startsWith("/") then sys.error(s"$label '$name' '@path' must be a relative directory, got '$value'")
    if value.split("[/\\\\]").contains("..") then
      sys.error(s"$label '$name' '@path' must not contain '..' segments, got '$value'")

  /** Extracts the single fenced code block from a StaticAsset section body. Validates that:
    *   - exactly one fenced block is present,
    *   - the opening fence carries a language tag,
    *   - the language tag matches the declared content type,
    *   - no non-blank lines appear outside the fence.
    *
    * @return the verbatim content between the fence lines, preserving its trailing newline.
    */
  private def extractFencedBody(name: String, sectionBody: String, contentType: AssetContentType): String =
    val label = "StaticAsset block"
    val lines = sectionBody.split("\n", -1).toVector
    val openIdx = lines.indexWhere(fenceOpenPattern.findFirstMatchIn(_).isDefined)
    if openIdx < 0 then
      sys.error(s"$label '$name' body must contain a fenced code block (```$${language} ... ```)")

    val fenceOpenPattern(rawTag) = lines(openIdx): @unchecked
    validateFenceTag(name, rawTag.trim, contentType, label)
    rejectNonBlankOutsideFence(lines.take(openIdx), name, label, "before")

    val afterOpen = lines.drop(openIdx + 1)
    val relativeClose = afterOpen.indexWhere(fenceClosePattern.findFirstMatchIn(_).isDefined)
    if relativeClose < 0 then sys.error(s"$label '$name' fenced code block is not closed (missing trailing ```)")
    val closeIdx = openIdx + 1 + relativeClose

    if lines.drop(closeIdx + 1).exists(fenceOpenPattern.findFirstMatchIn(_).isDefined) then
      sys.error(s"$label '$name' body must contain exactly one fenced code block, found additional fences")
    rejectNonBlankOutsideFence(lines.drop(closeIdx + 1), name, label, "after")

    lines.slice(openIdx + 1, closeIdx).mkString("", "\n", "\n")

  private def validateFenceTag(name: String, tag: String, contentType: AssetContentType, label: String): Unit =
    val expected = contentType.languageTags.toList.sorted.mkString(", ")
    if tag.isEmpty then
      sys.error(s"$label '$name' fenced body must declare a language tag matching the content type (expected one of: $expected)")
    if !contentType.matchesLanguageTag(tag) then
      sys.error(
        s"$label '$name' fenced language tag '$tag' does not match content type '${contentType.mime}'. Expected one of: $expected"
      )

  private def rejectNonBlankOutsideFence(slice: Vector[String], name: String, label: String, where: String): Unit =
    if slice.exists(_.trim.nonEmpty) then
      sys.error(s"$label '$name' body must contain only the fenced code block; found non-blank content $where the fence")
