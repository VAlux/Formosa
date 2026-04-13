package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.parser.ParserShared.*

private[lang] object CallableParserSupport:

  /** Captures all lines in the current callable section up to the next `###` heading. */
  def callableSectionText[$: P]: P[String] =
    P((!("###" ~ !"#") ~ (CharsWhile(_ != '\n', 0) ~ nl).!).rep.map(_.mkString))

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
