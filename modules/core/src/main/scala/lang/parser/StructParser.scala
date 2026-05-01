package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.model.flow.Flow.{FieldDef, StructDef}
import lang.parser.ParserShared.*

private[lang] object StructParser:

  /** Parses a complete struct declaration: heading + one or more field bullets. */
  def structDecl[$: P]: P[StructDef] =
    P(structHeading ~ structMeta.rep ~ structField.rep(1)).map { case (name, fields) =>
      StructDef(name, fields.toList)
    }

  /** Parses `## Struct: Name` heading. */
  private def structHeading[$: P]: P[String] =
    P("##" ~ ws.rep(1) ~ "Struct:" ~ ws.rep(1) ~ ident ~ CharsWhile(_ != '\n', 0) ~ nl)

  /** Parses struct metadata lines such as `@derives json as ...`; semantic validation happens in Parser. */
  private def structMeta[$: P]: P[Unit] =
    P(ws.rep ~ "@derives" ~ CharsWhile(_ != '\n', 0) ~ nl).map(_ => ())

  /** Parses a single struct field bullet: `- fieldName: type`. */
  private def structField[$: P]: P[FieldDef] =
    P(ws.rep ~ "-" ~ ws.rep(1) ~ ident ~ ws.rep ~ ":" ~ ws.rep ~ typeName ~ CharsWhile(_ != '\n', 0) ~ nl)
      .map(FieldDef(_, _))
