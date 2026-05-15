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
