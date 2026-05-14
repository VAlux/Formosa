package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.model.*
import lang.parser.CallableParserSupport.*
import lang.parser.ParserShared.*

private[lang] object BlockParser:
  def block[$: P]: P[BlockDef] =
    P(
      for
        header <- blockHeading
        meta <- callableMetadata
        section <- callableSectionText
      yield
        val BlockHeading(name, inputs, output) = header
        val (desc, tests) = TestParser.parseCallableSection("Block", name, section, allowTests = true)
        val promptTemplate =
          try PromptTemplate.parse(desc)
          catch
            case e: RuntimeException => sys.error(s"Block '$name' has invalid prompt interpolation: ${e.getMessage}")
        BlockDef(
          name = name,
          inputs = inputs,
          output = output,
          description = desc,
          tests = tests,
          promptTemplate = promptTemplate,
          declaredEffects = meta.declaredEffects
        )
    )

  def assetBlock[$: P]: P[BlockDef] =
    P(
      for
        header <- assetHeading
        meta <- callableMetadata
        section <- callableSectionText
      yield
        val AssetHeading(name, inputs, output) = header
        if output.tpe != FormosaType.String then
          sys.error(s"Asset block '$name' must declare output type 'string', got '${output.tpe.render}'")
        val (mimeOpt, pathOpt, sectionBody) = extractAssetDirectives(name, section)
        val mime = mimeOpt.getOrElse(
          sys.error(s"Asset block '$name' is missing required '@content-type' directive")
        )
        val contentType = AssetContentType.fromMime(mime).getOrElse(
          sys.error(
            s"Asset block '$name' declares unsupported content type '$mime'. " +
              s"Supported: ${AssetContentType.supportedMimes.mkString(", ")}"
          )
        )
        val outputPath = pathOpt.getOrElse("")
        val (desc, _) = TestParser.parseCallableSection("Asset block", name, sectionBody, allowTests = false)
        val promptTemplate =
          try PromptTemplate.parse(desc)
          catch
            case e: RuntimeException =>
              sys.error(s"Asset block '$name' has invalid prompt interpolation: ${e.getMessage}")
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
    )

  def staticAssetBlock[$: P]: P[BlockDef] =
    P(
      for
        header <- staticAssetHeading
        meta <- callableMetadata
        section <- callableSectionText
      yield
        val AssetHeading(name, inputs, output) = header
        if inputs.nonEmpty then
          sys.error(s"StaticAsset block '$name' must declare an empty parameter list in V1, got (${inputs.map(p => s"${p.name}: ${p.tpe.render}").mkString(", ")})")
        if output.tpe != FormosaType.String then
          sys.error(s"StaticAsset block '$name' must declare output type 'string', got '${output.tpe.render}'")
        val (mimeOpt, pathOpt, sectionBody) = extractAssetDirectives(name, section)
        val mime = mimeOpt.getOrElse(
          sys.error(s"StaticAsset block '$name' is missing required '@content-type' directive")
        )
        val contentType = AssetContentType.fromMime(mime).getOrElse(
          sys.error(
            s"StaticAsset block '$name' declares unsupported content type '$mime'. " +
              s"Supported: ${AssetContentType.supportedMimes.mkString(", ")}"
          )
        )
        val outputPath = pathOpt.getOrElse("")
        val content = extractFencedBody(name, sectionBody, contentType)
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
    )

  def effect[$: P]: P[BlockDef] =
    P(
      for
        header <- effectHeading
        meta <- callableMetadata
        section <- callableSectionText
      yield
        val EffectHeading(name, inputs) = header
        val (desc, _) = TestParser.parseCallableSection("Effect block", name, section, allowTests = false)
        val promptTemplate =
          try PromptTemplate.parse(desc)
          catch
            case e: RuntimeException =>
              sys.error(s"Effect block '$name' has invalid prompt interpolation: ${e.getMessage}")

        BlockDef(
          name = name,
          inputs = inputs,
          output = Port("_", FormosaType.Unit),
          description = desc,
          tests = Nil,
          promptTemplate = promptTemplate,
          isEffect = true,
          declaredEffects = meta.declaredEffects
        )
    )

  /** Parses `### blockName(params) -> [name:]type`. */
  private def blockHeading[$: P]: P[BlockHeading] =
    P(
      "###" ~ ws.rep(1) ~ !("Flow:") ~ !("Builtin:") ~ !("Effect:") ~ !("Asset:") ~ !("StaticAsset:") ~ ident ~ ws.rep ~
        portList ~ ws.rep ~ "->" ~ ws.rep ~ outputSpec ~
        CharsWhile(_ != '\n', 0) ~ nl
    ).map { case (name, inputs, (optOutName, tpe)) =>
      BlockHeading(name, inputs, Port(optOutName.getOrElse(name), tpe))
    }

  /** Parses `### Effect: name(params)`. Output port is always Port("_", "unit"). */
  private def effectHeading[$: P]: P[EffectHeading] =
    P(
      "###" ~ ws.rep(1) ~ "Effect:" ~ ws.rep(1) ~ ident ~ ws.rep ~
        portList ~ (ws.rep ~ "->" ~ ws.rep ~ "unit").? ~
        CharsWhile(_ != '\n', 0) ~ nl
    ).map { case (name, inputs) => EffectHeading(name, inputs) }

  /** Parses `### Asset: name(params) -> [name:]string`. */
  private def assetHeading[$: P]: P[AssetHeading] =
    P(
      "###" ~ ws.rep(1) ~ "Asset:" ~ ws.rep(1) ~ ident ~ ws.rep ~
        portList ~ ws.rep ~ ("->" ~ ws.rep ~ outputSpec).? ~
        CharsWhile(_ != '\n', 0) ~ nl
    ).map { case (name, inputs, outputOpt) =>
      val (optOutName, tpe) = outputOpt.getOrElse((Some("body"), FormosaType.String))
      AssetHeading(name, inputs, Port(optOutName.getOrElse("body"), tpe))
    }

  /** Parses `### StaticAsset: name() -> [body:]string`. Empty parameter list is enforced in V1 by the parsing
    * function (not the heading parser) so the diagnostic message can be explicit.
    */
  private def staticAssetHeading[$: P]: P[AssetHeading] =
    P(
      "###" ~ ws.rep(1) ~ "StaticAsset:" ~ ws.rep(1) ~ ident ~ ws.rep ~
        portList ~ ws.rep ~ ("->" ~ ws.rep ~ outputSpec).? ~
        CharsWhile(_ != '\n', 0) ~ nl
    ).map { case (name, inputs, outputOpt) =>
      val (optOutName, tpe) = outputOpt.getOrElse((Some("body"), FormosaType.String))
      AssetHeading(name, inputs, Port(optOutName.getOrElse("body"), tpe))
    }

  private val contentTypePattern = raw"^\s*@content-type\s+(\S.*?)\s*$$".r
  private val pathPattern = raw"^\s*@path\s+(\S.*?)\s*$$".r

  /** Scans the asset section for `@content-type` and `@path` directive lines, returning the captured values along with
    * the section text with the directive lines stripped out.
    */
  private def extractAssetDirectives(name: String, section: String): (Option[String], Option[String], String) =
    val lines = section.split("\n", -1).toVector
    var mime: Option[String] = None
    var path: Option[String] = None
    val kept = scala.collection.mutable.ArrayBuffer.empty[String]
    lines.foreach { line =>
      line match
        case contentTypePattern(value) =>
          if mime.nonEmpty then sys.error(s"Asset block '$name' declares '@content-type' more than once")
          mime = Some(value)
        case pathPattern(value) =>
          if path.nonEmpty then sys.error(s"Asset block '$name' declares '@path' more than once")
          val normalized = value.trim
          validateAssetPath(name, normalized)
          path = Some(normalized)
        case other =>
          kept += other
    }
    (mime, path, kept.mkString("\n"))

  private def validateAssetPath(name: String, value: String): Unit =
    if value.startsWith("/") then
      sys.error(s"Asset block '$name' '@path' must be a relative directory, got '$value'")
    if value.split("[/\\\\]").exists(_ == "..") then
      sys.error(s"Asset block '$name' '@path' must not contain '..' segments, got '$value'")

  private val fenceOpenPattern = raw"^\s*```([A-Za-z0-9_+\-]*)\s*$$".r
  private val fenceClosePattern = raw"^\s*```\s*$$".r

  /** Extracts the single fenced code block from a StaticAsset section body. Validates that:
    *   - exactly one fenced block is present,
    *   - the opening fence carries a language tag,
    *   - the language tag matches the declared content type,
    *   - no non-blank lines appear outside the fence.
    *
    * Returns the verbatim content between the fence lines, preserving its trailing newline.
    */
  private def extractFencedBody(name: String, sectionBody: String, contentType: AssetContentType): String =
    val lines = sectionBody.split("\n", -1).toVector
    val openIdx = lines.indexWhere(line => fenceOpenPattern.findFirstMatchIn(line).isDefined)
    if openIdx < 0 then
      sys.error(s"StaticAsset block '$name' body must contain a fenced code block (```$${language} ... ```)")
    val fenceOpenPattern(rawTag) = lines(openIdx): @unchecked
    val tag = rawTag.trim
    if tag.isEmpty then
      sys.error(
        s"StaticAsset block '$name' fenced body must declare a language tag matching the content type " +
          s"(expected one of: ${contentType.languageTags.toList.sorted.mkString(", ")})"
      )
    if !contentType.matchesLanguageTag(tag) then
      sys.error(
        s"StaticAsset block '$name' fenced language tag '$tag' does not match content type '${contentType.mime}'. " +
          s"Expected one of: ${contentType.languageTags.toList.sorted.mkString(", ")}"
      )

    val beforeFence = lines.take(openIdx)
    if beforeFence.exists(_.trim.nonEmpty) then
      sys.error(s"StaticAsset block '$name' body must contain only the fenced code block; found non-blank content before the fence")

    val afterOpen = lines.drop(openIdx + 1)
    val relativeClose = afterOpen.indexWhere(line => fenceClosePattern.findFirstMatchIn(line).isDefined)
    if relativeClose < 0 then
      sys.error(s"StaticAsset block '$name' fenced code block is not closed (missing trailing ```)")
    val closeIdx = openIdx + 1 + relativeClose

    val extraOpenAfterClose =
      lines.drop(closeIdx + 1).indexWhere(line => fenceOpenPattern.findFirstMatchIn(line).isDefined)
    if extraOpenAfterClose >= 0 then
      sys.error(s"StaticAsset block '$name' body must contain exactly one fenced code block, found additional fences")

    val afterFence = lines.drop(closeIdx + 1)
    if afterFence.exists(_.trim.nonEmpty) then
      sys.error(s"StaticAsset block '$name' body must contain only the fenced code block; found non-blank content after the fence")

    val contentLines = lines.slice(openIdx + 1, closeIdx)
    contentLines.mkString("", "\n", "\n")
