package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.model.*
import lang.parser.CallableParserSupport.*
import lang.parser.ParserKit.*

/** Parser for `### blockName(...)` and `### Effect: name(...)` headings. Both forms produce a [[BlockDef]] but differ
  * in their treatment of the output port, the allowance of tests, and the `isEffect` flag.
  */
private[lang] object BlockParser:

  /** Pure (LLM-driven) block: `### blockName(params) -> [name:]type`. */
  def block[$: P]: P[BlockDef] =
    P(
      for
        header <- blockHeading
        meta <- callableMetadata
        section <- callableSectionText
      yield
        val BlockHeading(name, inputs, output) = header
        val (desc, tests) = TestParser.parseCallableSection("Block", name, section, allowTests = true)
        blockDef(
          name = name,
          inputs = inputs,
          output = output,
          description = desc,
          tests = tests,
          declaredEffects = meta.declaredEffects,
          isEffect = false,
          ownerKind = "Block"
        )
    )

  /** Effect block: `### Effect: name(params) (-> unit)?`. Output is always `Port("_", "unit")`. Tests are not
    * allowed because effects can have observable side-effects.
    */
  def effect[$: P]: P[BlockDef] =
    P(
      for
        header <- effectHeading
        meta <- callableMetadata
        section <- callableSectionText
      yield
        val EffectHeading(name, inputs) = header
        val (desc, _) = TestParser.parseCallableSection("Effect block", name, section, allowTests = false)
        blockDef(
          name = name,
          inputs = inputs,
          output = Port("_", FormosaType.Unit),
          description = desc,
          tests = Nil,
          declaredEffects = meta.declaredEffects,
          isEffect = true,
          ownerKind = "Effect block"
        )
    )

  /** Common [[BlockDef]] construction shared by `block` and `effect`, including prompt-template parsing with the
    * owner-kind-prefixed error message.
    */
  private def blockDef(
      name: String,
      inputs: List[Port],
      output: Port,
      description: String,
      tests: List[lang.CallableTest],
      declaredEffects: Option[EffectSet],
      isEffect: Boolean,
      ownerKind: String
  ): BlockDef =
    val promptTemplate =
      try PromptTemplate.parse(description)
      catch
        case e: RuntimeException =>
          sys.error(s"$ownerKind '$name' has invalid prompt interpolation: ${e.getMessage}")
    BlockDef(
      name = name,
      inputs = inputs,
      output = output,
      description = description,
      tests = tests,
      promptTemplate = promptTemplate,
      isEffect = isEffect,
      declaredEffects = declaredEffects
    )

  /** Parses `### blockName(params) -> [name:]type`. Rejects every reserved heading prefix so that block parsing does
    * not accidentally consume `Flow:`, `Builtin:`, `Effect:`, `Asset:` or `StaticAsset:` definitions.
    */
  private def blockHeading[$: P]: P[BlockHeading] =
    P(
      "###" ~ ws.rep(1) ~
        !("Flow:") ~ !("Builtin:") ~ !("Effect:") ~ !("Asset:") ~ !("StaticAsset:") ~
        ident ~ ws.rep ~ portList ~ ws.rep ~ "->" ~ ws.rep ~ outputSpec ~
        CharsWhile(_ != '\n', 0) ~ nl
    ).map { case (name, inputs, (optOutName, tpe)) =>
      BlockHeading(name, inputs, Port(optOutName.getOrElse(name), tpe))
    }

  /** Parses `### Effect: name(params)`. The optional `-> unit` is accepted for symmetry with other callables but the
    * output port is always synthesised as `Port("_", "unit")`.
    */
  private def effectHeading[$: P]: P[EffectHeading] =
    P(
      "###" ~ ws.rep(1) ~ "Effect:" ~ ws.rep(1) ~ ident ~ ws.rep ~
        portList ~ (ws.rep ~ "->" ~ ws.rep ~ "unit").? ~
        CharsWhile(_ != '\n', 0) ~ nl
    ).map { case (name, inputs) => EffectHeading(name, inputs) }
