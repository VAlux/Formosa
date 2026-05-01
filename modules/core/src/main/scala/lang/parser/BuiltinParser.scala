package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.model.{BlockHeading, BuiltinDef, Port}
import lang.parser.CallableParserSupport.*
import lang.parser.ParserShared.*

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
        val families = effects.map(_.takeWhile(_ != '.')).filter(_.nonEmpty).toList.distinct
        val runtimeFamily = families match
          case family :: Nil => family
          case Nil           => sys.error(s"Builtin '$name': cannot infer runtime family from empty effect names")
          case many =>
            sys.error(s"Builtin '$name': effects span multiple runtime families: ${many.sorted.mkString(", ")}")

        BuiltinDef(name, inputs, output, desc, runtimeFamily, effects)
    )

  /** Parses `### Builtin: name(params) -> [name:]type`. */
  private def builtinHeading[$: P]: P[BlockHeading] =
    P(
      "###" ~ ws.rep(1) ~ "Builtin:" ~ ws.rep(1) ~ ident ~ ws.rep ~
        portList ~ ws.rep ~ "->" ~ ws.rep ~ outputSpec ~
        CharsWhile(_ != '\n', 0) ~ nl
    ).map { case (name, inputs, (optOutName, tpe)) =>
      BlockHeading(name, inputs, Port(optOutName.getOrElse(name), tpe))
    }
