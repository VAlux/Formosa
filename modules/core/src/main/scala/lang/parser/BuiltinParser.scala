package lang.parser

import lang.model.EffectSet

private[parser] object BuiltinParser:
  /** Returns the single runtime-family prefix shared by every effect in `effects`. Empty effect names contribute no
    * family. Mixed prefixes are rejected because the compiler links each builtin into exactly one runtime backend.
    */
  def runtimeFamilyFor(name: String, effects: EffectSet): String =
    val families = effects.map(_.takeWhile(_ != '.')).filter(_.nonEmpty).toList.distinct
    families match
      case family :: Nil => family
      case Nil           => sys.error(s"Builtin '$name': cannot infer runtime family from empty effect names")
      case many          => sys.error(s"Builtin '$name': effects span multiple runtime families: ${many.sorted.mkString(", ")}")
