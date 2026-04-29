package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.model.flow.FlowLiteral
import lang.model.{FormosaType, Port}

private[lang] object ParserShared:

  def ws[$: P]: P[Unit] = P(CharIn(" \t"))

  def anyLine[$: P]: P[Unit] = P(CharsWhile(_ != '\n', 0) ~ nl)

  def nl[$: P]: P[Unit] = P(("\r\n" | "\n").rep(1))

  /** Parses any source type expression, including recursive array syntax like `[int: 16]`. */
  def typeName[$: P]: P[FormosaType] = P(arrayType | ident.map(toNamedOrScalarType))

  /** Parses the fixed-size array type syntax `[elementType: size]`. */
  def arrayType[$: P]: P[FormosaType] =
    P("[" ~ ws.rep ~ typeName ~ ws.rep ~ ":" ~ ws.rep ~ CharIn("0-9").rep(1).!.map(_.toInt) ~ ws.rep ~ "]")
      .map(FormosaType.Array(_, _))

  def capabilityName[$: P]: P[String] =
    P((ident ~ ("." ~ ident).rep).!).map(_.trim)

  /** Alphanumeric identifier including underscore, min 1 char. */
  def ident[$: P]: P[String] =
    P(CharsWhileIn("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_").!)

  /** Parses a parenthesised port list: `(a: int, b: int)` or `()`. */
  def portList[$: P]: P[List[Port]] =
    P(
      "(" ~ ws.rep ~
        (portParam ~ (ws.rep ~ "," ~ ws.rep ~ portParam).rep).?.map {
          case None            => Nil
          case Some((h, tail)) => h :: tail.toList
        } ~
        ws.rep ~ ")"
    )

  def stringLiteral[$: P]: P[String] =
    P(
      "\"" ~/ (
        (CharsWhile(c => c != '"' && c != '\\').!).map(identity[String]) |
          ("\\" ~ AnyChar.!).map {
            case "\""  => "\""
            case "\\"  => "\\"
            case "n"   => "\n"
            case "t"   => "\t"
            case other => s"\\$other"
          }
      ).rep.map(_.mkString) ~ "\""
    )

  def boolLiteral[$: P]: P[FlowLiteral] =
    P("true".!.map(_ => FlowLiteral.Bool(true)) | "false".!.map(_ => FlowLiteral.Bool(false)))

  def unitLiteral[$: P]: P[FlowLiteral] =
    P("unit".!.map(_ => FlowLiteral.Unit))

  def numberLiteral[$: P]: P[FlowLiteral] =
    P(("-".? ~ CharIn("0-9").rep(1) ~ ("." ~ CharIn("0-9").rep(1)).?).!).map { raw =>
      if raw.contains(".") then FlowLiteral.Float64(raw.toDouble)
      else
        val value = raw.toLong
        if value.isValidInt then FlowLiteral.Int32(value.toInt) else FlowLiteral.Int64(value)
    }

  /** Parses the return type after `->`. Accepts either an explicit `name: type` form or a bare `type`, returning
    * `(Some(name), tpe)` or `(None, tpe)` respectively. When the name is absent the block name is used as the output
    * port name.
    */
  def outputSpec[$: P]: P[(Option[String], FormosaType)] =
    P((ident ~ ws.rep ~ ":" ~ ws.rep ~ typeName).map((n, t) => (Some(n), t)) | typeName.map(t => (None, t)))

  /** Splits `s` on commas that are at brace/bracket depth 0, allowing JSON objects as argument values. */
  def splitTopLevel(input: String): Array[String] =
    val result = collection.mutable.ArrayBuffer[String]()
    var depth = 0
    var start = 0
    var i = 0
    while i < input.length do
      input(i) match
        case '{' | '[' => depth += 1
        case '}' | ']' => depth -= 1
        case ',' if depth == 0 =>
          result += input.substring(start, i)
          start = i + 1
        case _ =>

      i += 1
    result += input.substring(start)
    result.toArray

  /** Maps source type tokens to builtin semantic types, falling back to named program-defined types. */
  private def toNamedOrScalarType(name: String): FormosaType = name match
    case "int"    => FormosaType.Int32
    case "long"   => FormosaType.Int64
    case "float"  => FormosaType.Float32
    case "double" => FormosaType.Float64
    case "string" => FormosaType.String
    case "bytes"  => FormosaType.Bytes
    case "bool"   => FormosaType.Bool
    case "unit"   => FormosaType.Unit
    case other    => FormosaType.Named(other)

  /** Parses a single typed port parameter: `name: type`. */
  private def portParam[$: P]: P[Port] =
    P(ident ~ ws.rep ~ ":" ~ ws.rep ~ typeName).map(Port(_, _))

  def indentWidth(content: String): Int =
    content.takeWhile(c => c == ' ' || c == '\t').foldLeft(0) {
      case (acc, ' ')  => acc + 1
      case (acc, '\t') => acc + 2
      case (acc, _)    => acc
    }
