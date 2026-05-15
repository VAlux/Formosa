package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.model.flow.FlowLiteral
import lang.model.{FormosaType, Port}

/** Lexical building blocks shared by every fastparse-based callable parser: whitespace, identifiers, literals,
  * port/parameter lists, type names, and a few small text utilities.
  *
  * Rules are intentionally *not* whitespace-sensitive; each grammar opts in to whitespace via explicit `ws.rep` /
  * `ws.rep(1)` so that significant indentation can be preserved when needed (notably by [[FlowBodyParser]]).
  */
private[lang] object ParserKit:

  // ───── primitives ──────────────────────────────────────────────────────────

  /** Horizontal whitespace: one space or tab. */
  def ws[$: P]: P[Unit] = P(CharIn(" \t"))

  /** Newline (LF or CRLF), one or more. */
  def nl[$: P]: P[Unit] = P(("\r\n" | "\n").rep(1))

  /** Consumes the remainder of the current line including its terminator. */
  def anyLine[$: P]: P[Unit] = P(CharsWhile(_ != '\n', 0) ~ nl)

  /** Alphanumeric identifier including underscore, min 1 char. */
  def ident[$: P]: P[String] =
    P(CharsWhileIn("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_").!)

  /** Dotted capability name such as `io.fs.read`. */
  def capabilityName[$: P]: P[String] =
    P((ident ~ ("." ~ ident).rep).!).map(_.trim)

  // ───── literals ────────────────────────────────────────────────────────────

  def stringLiteral[$: P]: P[String] =
    P(
      "\"" ~/ (
        CharsWhile(c => c != '"' && c != '\\').!.map(identity[String]) |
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

  /** Recognises a signed integer or decimal literal and chooses the narrowest numeric representation that fits. */
  def numberLiteral[$: P]: P[FlowLiteral] =
    P(("-".? ~ CharIn("0-9").rep(1) ~ ("." ~ CharIn("0-9").rep(1)).?).!).map { raw =>
      if raw.contains(".") then FlowLiteral.Float64(raw.toDouble)
      else
        val value = raw.toLong
        if value.isValidInt then FlowLiteral.Int32(value.toInt) else FlowLiteral.Int64(value)
    }

  // ───── types and ports ─────────────────────────────────────────────────────

  /** Parses any source type expression, including recursive array syntax like `[int: 16]`. */
  def typeName[$: P]: P[FormosaType] = P(arrayType | ident.map(toNamedOrScalarType))

  /** Parses the fixed-size array type syntax `[elementType: size]`. */
  def arrayType[$: P]: P[FormosaType] =
    P("[" ~ ws.rep ~ typeName ~ ws.rep ~ ":" ~ ws.rep ~ CharIn("0-9").rep(1).!.map(_.toInt) ~ ws.rep ~ "]")
      .map(FormosaType.Array(_, _))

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

  /** Parses the return type after `->`. Accepts either an explicit `name: type` form or a bare `type`, returning
    * `(Some(name), tpe)` or `(None, tpe)` respectively. When the name is absent the block name is used as the
    * output port name.
    */
  def outputSpec[$: P]: P[(Option[String], FormosaType)] =
    P((ident ~ ws.rep ~ ":" ~ ws.rep ~ typeName).map((n, t) => (Some(n), t)) | typeName.map(t => (None, t)))

  /** A single typed port parameter: `name: type`. */
  private def portParam[$: P]: P[Port] =
    P(ident ~ ws.rep ~ ":" ~ ws.rep ~ typeName).map(Port(_, _))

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

  // ───── text utilities ──────────────────────────────────────────────────────

  /** Splits `s` on commas that are at brace/bracket depth 0, allowing JSON objects as argument values. */
  def splitTopLevel(input: String): Array[String] =
    val result = collection.mutable.ArrayBuffer.empty[String]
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

  /** Computes the indent width of `content`, counting a tab as two spaces. Used by [[FlowBodyParser]] to detect
    * sibling/child alignment without normalising the original text.
    */
  def indentWidth(content: String): Int =
    content.takeWhile(c => c == ' ' || c == '\t').foldLeft(0) {
      case (acc, ' ')  => acc + 1
      case (acc, '\t') => acc + 2
      case (acc, _)    => acc
    }
