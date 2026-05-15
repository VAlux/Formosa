package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.model.flow.Flow.{FieldDef, StructDef}
import lang.parser.ParserKit.*

/** Parser for `## Struct: Name` definitions.
  *
  * A struct is a heading followed by zero or more `@derives` metadata lines and one or more `- name: type` field
  * bullets. The metadata lines are merely consumed here; their semantic validation happens later in
  * [[SourceLayoutScanner]] / [[ProgramBuilder]] where the struct context is available.
  */
private[lang] object StructParser:

  def structDecl[$: P]: P[StructDef] =
    P(structHeading ~ structMeta.rep ~ structField.rep(1)).map { case (name, fields) =>
      StructDef(name, fields.toList)
    }

  private def structHeading[$: P]: P[String] =
    P("##" ~ ws.rep(1) ~ "Struct:" ~ ws.rep(1) ~ ident ~ CharsWhile(_ != '\n', 0) ~ nl)

  /** `@derives` lines attached to a struct. They are recognised here only so they don't break the field parser;
    * the [[SourceLayoutScanner]] does the actual capture and validation.
    */
  private def structMeta[$: P]: P[Unit] =
    P(ws.rep ~ "@derives" ~ CharsWhile(_ != '\n', 0) ~ nl).map(_ => ())

  /** A single bullet: `- fieldName: type`. Trailing content on the line is tolerated for documentation. */
  private def structField[$: P]: P[FieldDef] =
    P(ws.rep ~ "-" ~ ws.rep(1) ~ ident ~ ws.rep ~ ":" ~ ws.rep ~ typeName ~ CharsWhile(_ != '\n', 0) ~ nl)
      .map(FieldDef(_, _))
