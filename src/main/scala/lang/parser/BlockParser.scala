package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.parser.CallableParserSupport.*
import lang.parser.ParserShared.*
import lang.{BlockDef, FormosaType, Port}

private[lang] object BlockParser:

  def block[$: P]: P[BlockDef] =
    P(
      for
        header <- blockHeading
        meta <- callableMetadata
        section <- callableSectionText
      yield
        val (name, inputs, output) = header
        val (desc, tests) = TestParser.parseCallableSection("Block", name, section, allowTests = true)
        BlockDef(
          name,
          inputs,
          output,
          desc,
          tests,
          declaredEffects = meta.declaredEffects
        )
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

  def effect[$: P]: P[BlockDef] =
    P(
      for
        header <- effectHeading
        meta <- callableMetadata
        section <- callableSectionText
      yield
        val (name, inputs) = header
        val (desc, _) = TestParser.parseCallableSection("Effect block", name, section, allowTests = false)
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

  /** Parses `### Effect: name(params)`. Output port is always Port("_", "unit"). */
  private def effectHeading[$: P]: P[(String, List[Port])] =
    P(
      "###" ~ ws.rep(1) ~ "Effect:" ~ ws.rep(1) ~ ident ~ ws.rep ~
        portList ~ (ws.rep ~ "->" ~ ws.rep ~ "unit").? ~
        CharsWhile(_ != '\n', 0) ~ nl
    )
