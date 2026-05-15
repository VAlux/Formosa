package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.parser.ParserKit.*

/** Shared building blocks for the callable parsers (block, effect, builtin, flow, asset).
  *
  * Each callable looks the same at the top level: heading → optional `@effects` metadata lines → section text up to
  * the next `###` heading. This object provides the metadata and section rules so each callable parser can focus on
  * its heading and body shape.
  */
private[lang] object CallableParserSupport:

  /** Captures every line in the current callable section up to (but not including) the next `###`-prefixed heading.
    * Returns the captured text verbatim so callers can run their own line-based body parser on it.
    */
  def callableSectionText[$: P]: P[String] =
    P((!("###" ~ !"#") ~ (CharsWhile(_ != '\n', 0) ~ nl).!).rep.map(_.mkString))

  /** Parses zero or more `@effects` directives that immediately follow a callable heading and folds them into a
    * single [[RawCallableMeta]] by unioning the declared effect sets.
    */
  def callableMetadata[$: P]: P[RawCallableMeta] =
    P(metadataEffects.rep.map(_.foldLeft(RawCallableMeta())(mergeMeta)))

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
