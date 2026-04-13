package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.Example
import lang.parser.ParserShared.*
import ujson.Arr

private[lang] object CallableParserSupport:

  /** Matches a single description line for a block/effect/builtin section.
    *
    * This intentionally accepts prose bullet lines so instruction lists remain part of the parsed description and
    * therefore affect crystallization digests. Only example bullets of the form `- ... == ...` are excluded here and
    * captured by [[exampleRawLine]] instead.
    */
  private def descLine[$: P]: P[String] =
    P(!("###") ~ !("@") ~ !("\n") ~ CharsWhile(_ != '\n').! ~ nl)
      .map(_.trim)
      .filter(line => !(line.startsWith("-") && line.contains("==")))
      .filter(_.nonEmpty)

  /** Accepts either a captured description line or a blank separator line inside a description paragraph. */
  private def descOrBlank[$: P]: P[Option[String]] =
    P(descLine.map(Some(_)) | nl.map(_ => None))

  /** Collects the block description: all prose lines and blank lines up to the first bullet item or heading. Blank
    * lines between paragraphs are kept as word separators so multi-paragraph descriptions are joined into one string.
    */
  def descriptionParagraph[$: P]: P[String] =
    P(descOrBlank.rep.map(_.toList.flatten.mkString(" ").trim))

  /** Matches a raw example line of the form `- blockName(a=val, b=val) == expected`. Lines without `==` are rejected so
    * wire lines inside flows are never captured.
    */
  private def exampleRawLine[$: P]: P[String] =
    P(ws.rep ~ "-" ~ ws.rep ~ CharsWhile(_ != '\n').! ~ nl).filter(_.contains("=="))

  /** Extracts positional arg values from a named-arg call expression. `add(a=40, b=2)` → `Arr(40, 2)`. The arg names
    * are parsed but discarded; values are kept in declaration order.
    */
  private def namedArgsToArr(callPart: String): Arr =
    val open = callPart.indexOf('(')
    val close = callPart.lastIndexOf(')')
    if open < 0 || close <= open then ujson.Arr()
    else
      val inner = callPart.substring(open + 1, close).trim
      if inner.isEmpty then ujson.Arr()
      else
        val values = splitTopLevel(inner).map { seg =>
          val eq = seg.indexOf('=')
          if eq >= 0 then ujson.read(seg.substring(eq + 1).trim)
          else ujson.read(seg.trim)
        }
        ujson.Arr(values*)

  private def exampleFromLine(line: String): Example =
    val Array(call, expected) = line.split("==", 2).map(_.trim)
    Example(namedArgsToArr(call), ujson.read(expected))

  private def examplesHeading[$: P]: P[Unit] =
    P("#### Examples" ~ ws.rep ~ nl ~ nl.rep)

  def examples[$: P]: P[List[Example]] =
    P(examplesHeading.? ~ exampleRawLine.rep.map(_.toList.map(exampleFromLine)))

  private def metadataEffects[$: P]: P[RawCallableMeta] =
    P(
      "@effects" ~ ws.rep(1) ~
        capabilityName
          .rep(1, sep = ws.rep ~ "," ~ ws.rep)
          .map(values => RawCallableMeta(declaredEffects = Some(values.toSet))) ~
        nl
    )

  private def mergeMeta(left: RawCallableMeta, right: RawCallableMeta): RawCallableMeta =
    RawCallableMeta(
      declaredEffects = (left.declaredEffects.toList ++ right.declaredEffects.toList).reduceOption(_ ++ _)
    )

  def callableMetadata[$: P]: P[RawCallableMeta] =
    P(metadataEffects.rep.map(_.foldLeft(RawCallableMeta())(mergeMeta)))
