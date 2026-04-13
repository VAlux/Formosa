package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.parser.ParserShared.*
import lang.{FieldDef, StructDef}

private[lang] object StructParser:

  /** Parses `## Struct: Name` heading. */
  def structHeading[$: P]: P[String] =
    P("##" ~ ws.rep(1) ~ "Struct:" ~ ws.rep(1) ~ ident ~ CharsWhile(_ != '\n', 0) ~ nl)

  /** Parses a single struct field bullet: `- fieldName: type`. */
  def structField[$: P]: P[FieldDef] =
    P(ws.rep ~ "-" ~ ws.rep(1) ~ ident ~ ws.rep ~ ":" ~ ws.rep ~ typeName ~ CharsWhile(_ != '\n', 0) ~ nl)
      .map(FieldDef(_, _))

  /** Parses a complete struct declaration: heading + one or more field bullets. */
  def structDecl[$: P]: P[StructDef] =
    P(structHeading ~ structField.rep(1)).map((name, fields) => StructDef(name, fields.toList))
