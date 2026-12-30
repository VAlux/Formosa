package lang.parser

import lang.model.{EffectSet, FormosaType, Port}

private[parser] object BuiltinParser:
  // These signatures are part of the runtime contract. A matching name alone cannot establish purity.
  private val primitives =
    import FormosaType.{Bool, Float32, Html, Int32, Int64, ListOf, String as Text}
    Map(
      "widenInt"       -> (List(Int32), Int64),
      "narrowLong"     -> (List(Int64), Int32),
      "stringRepeat"   -> (List(Text, Int32), Text),
      "stringLength"   -> (List(Text), Int32),
      "stringTrim"     -> (List(Text), Text),
      "stringContains" -> (List(Text, Text), Bool),
      "stringLines"    -> (List(Text), ListOf(Text)),
      "lowercase"      -> (List(Text), Text),
      "characters"     -> (List(Text), ListOf(Text)),
      "decimalValue"   -> (List(Text), Float32),
      "strings.length" -> (List(Text), Int32),
      "trustedHtml"    -> (List(Text), Html),
      "htmlText"       -> (List(Html), Text)
    )

  def purePrimitive(name: String): Boolean = primitives.contains(name)

  def effectsFor(name: String, inputs: List[Port], output: Port, declared: Option[EffectSet]): EffectSet =
    primitives.get(name) match
      case Some((args, result)) =>
        if declared.nonEmpty then sys.error(s"Pure builtin '$name' must not declare @effects")
        if inputs.map(_.tpe) != args || output.tpe != result then
          sys.error(s"Builtin '$name' requires signature (${args.mkString(", ")}) -> $result")
        EffectSet.empty
      case None => declared.getOrElse(sys.error(s"Builtin '$name' must declare @effects"))

  /** Returns the single runtime-family prefix shared by every effect in `effects`. Empty effect names contribute no
    * family. Mixed prefixes are rejected because the compiler links each builtin into exactly one runtime backend.
    */
  def runtimeFamilyFor(name: String, effects: EffectSet): String =
    val families = effects.map(_.takeWhile(_ != '.')).filter(_.nonEmpty).toList.distinct
    families match
      case family :: Nil => family
      case Nil if purePrimitive(name) => ModuleNames.moduleOf(name).getOrElse("foundation")
      case Nil           => sys.error(s"Builtin '$name': cannot infer runtime family from empty effect names")
      case many          => sys.error(s"Builtin '$name': effects span multiple runtime families: ${many.sorted.mkString(", ")}")
