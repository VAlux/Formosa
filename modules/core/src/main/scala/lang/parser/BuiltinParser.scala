package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.model.{BlockHeading, BuiltinDef, EffectSet, Port}
import lang.parser.CallableParserSupport.*
import lang.parser.ParserKit.*

/** Parser for `### Builtin: name(...)` headings.
  *
  * Builtins must declare a non-empty `@effects` set; the *runtime family* of the builtin is derived from the shared
  * prefix (the substring before the first `.`) of those effect names. A builtin whose declared effects mix prefixes
  * is rejected here because it cannot be dispatched to a single runtime backend.
  */
private[lang] object BuiltinParser:

  def builtin[$: P]: P[BuiltinDef] =
    P(
      for
        header <- builtinHeading
        meta <- callableMetadata
        section <- callableSectionText
      yield
        val BlockHeading(name, inputs, output) = header
        val (desc, _) = TestParser.parseCallableSection("Builtin", name, section, allowTests = false)
        val effects = meta.declaredEffects.getOrElse(sys.error(s"Builtin '$name' must declare @effects"))
        BuiltinDef(name, inputs, output, desc, runtimeFamilyFor(name, effects), effects)
    )

  /** Returns the single runtime-family prefix shared by every effect in `effects`. Empty effect names contribute no
    * family. Mixed prefixes are rejected because the compiler links each builtin into exactly one runtime backend.
    */
  private def runtimeFamilyFor(name: String, effects: EffectSet): String =
    val families = effects.map(_.takeWhile(_ != '.')).filter(_.nonEmpty).toList.distinct
    families match
      case family :: Nil => family
      case Nil           => sys.error(s"Builtin '$name': cannot infer runtime family from empty effect names")
      case many          => sys.error(s"Builtin '$name': effects span multiple runtime families: ${many.sorted.mkString(", ")}")

  /** Parses `### Builtin: name(params) -> [name:]type`. */
  private def builtinHeading[$: P]: P[BlockHeading] =
    P(
      "###" ~ ws.rep(1) ~ "Builtin:" ~ ws.rep(1) ~ ident ~ ws.rep ~
        portList ~ ws.rep ~ "->" ~ ws.rep ~ outputSpec ~
        CharsWhile(_ != '\n', 0) ~ nl
    ).map { case (name, inputs, (optOutName, tpe)) =>
      BlockHeading(name, inputs, Port(optOutName.getOrElse(name), tpe))
    }
