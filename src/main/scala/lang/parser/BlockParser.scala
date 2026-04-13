package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.parser.CallableParserSupport.*
import lang.parser.ParserShared.*
import lang.{BlockDef, FormosaType, Port}

private[lang] object BlockParser:

  /** Parses `### Effect: name(params)`. Output port is always Port("_", "unit"). */
  private def effectHeading[$: P]: P[(String, List[Port])] =
    P(
      "###" ~ ws.rep(1) ~ "Effect:" ~ ws.rep(1) ~ ident ~ ws.rep ~
        portList ~ (ws.rep ~ "->" ~ ws.rep ~ "unit").? ~
        CharsWhile(_ != '\n', 0) ~ nl
    )

  /** Parses `### blockName(params) -> [name:]type`. */
  private def blockHeading[$: P]: P[(String, List[Port], Port)] =
    P(
      "###" ~ ws.rep(1) ~ !("Flow:") ~ !("Builtin:") ~ !("Effect:") ~ ident ~ ws.rep ~
        portList ~ ws.rep ~ "->" ~ ws.rep ~ outputSpec ~
        CharsWhile(_ != '\n', 0) ~ nl
    ).map { case (name, inputs, (optOutName, tpe)) =>
      (name, inputs, Port(optOutName.getOrElse(name), tpe))
    }

  def block[$: P]: P[BlockDef] =
    P(
      for
        header <- blockHeading
        meta <- callableMetadata
        desc <- descriptionParagraph
        exs <- examples
      yield
        val (name, inputs, output) = header
        BlockDef(
          name,
          inputs,
          output,
          desc,
          exs,
          declaredEffects = meta.declaredEffects
        )
    )

  def effect[$: P]: P[BlockDef] =
    P(
      for
        header <- effectHeading
        meta <- callableMetadata
        desc <- descriptionParagraph
        _ <- examples
      yield
        val (name, inputs) = header
        BlockDef(
          name,
          inputs,
          Port("_", FormosaType.Unit),
          desc,
          Nil,
          isEffect = true,
          declaredEffects = meta.declaredEffects
        )
    )
