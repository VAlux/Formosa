package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.model.flow.FlowLiteral
import lang.model.{FormosaType, Port}

import java.nio.charset.StandardCharsets

/** Lexical building blocks shared by every fastparse-based callable parser: whitespace, identifiers, literals,
  * port/parameter lists, type names, and a few small text utilities.
  *
  * Rules are intentionally *not* whitespace-sensitive; each grammar opts in to whitespace via explicit `ws.rep` /
  * `ws.rep(1)` so that significant indentation can be preserved when needed (notably by [[FlowBodyParser]]).
  */
private[lang] object ParserKit:

  // ───── primitives ──────────────────────────────────────────────────────────

  /** Stands for a line break inside brackets. [[FlowLine.joinLiterals]] puts it into the joined line, so positions still
    * lead to the physical source line.
    */
  val lineBreak: Char = '\u000b'

  def lineBreaks(text: String): Int = text.count(_ == lineBreak)

  /** Horizontal whitespace, including a line break inside brackets. */
  def ws[$: P]: P[Unit] = P(CharIn(" \t\u000b"))

  /** Alphanumeric identifier including underscore, min 1 char. */
  def ident[$: P]: P[String] =
    P(CharsWhileIn("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_").!)

  /** Dotted capability name such as `io.fs.read`. */
  def capabilityName[$: P]: P[String] =
    P((ident ~ ("." ~ ident).rep).!).map(_.trim)

  // ───── literals ────────────────────────────────────────────────────────────

  def stringLiteral[$: P]: P[String] =
    P("\"" ~/ (CharsWhile(c => c != '"' && c != '\\').! | stringEscape).rep.map(_.mkString) ~ "\"").map(completeText)

  /** Text between the braces of an interpolated string such as `f"{won} won"`. `{{` and `}}` stand for one brace. */
  def formatText[$: P]: P[String] =
    P(
      (CharsWhile(c => !"\"\\{}".contains(c)).! | stringEscape | "{{".!.map(_ => "{") | "}}".!.map(_ => "}") |
        "}".!.map(_ => sys.error("Write '}}' for a closing brace in f\"...\""))).rep(1).map(_.mkString)
    ).map(completeText)

  private def stringEscape[$: P]: P[String] =
    P(
      ("\\u" ~/ CharsWhileIn("0-9a-fA-F", 0).!).map(unicodeEscape) |
        ("\\" ~ AnyChar.!).map {
          case "\""  => "\""
          case "\\"  => "\\"
          case "n"   => "\n"
          case "r"   => "\r"
          case "t"   => "\t"
          case other => sys.error(s"Unknown string escape '\\$other'. Use '\\\\' for a backslash")
        }
    )

  private def completeText(text: String): String =
    if !StandardCharsets.UTF_8.newEncoder().canEncode(text) then
      sys.error("Unicode escapes in a string must form complete characters")
    text

  /** The text with every character of a string literal replaced by a quote, so that scanners see only code at unchanged
    * positions. Empty when a literal has no end.
    */
  def maskStrings(text: String): Option[String] =
    val masked = StringBuilder(text)
    var idx = 0
    while idx < text.length do
      if text(idx) != '"' then idx += 1
      else
        stringEnd(text, idx) match
          case Some(end) =>
            while idx < end do
              masked.setCharAt(idx, '"')
              idx += 1
          case None => return None
    Some(masked.result())

  /** Position after the string literal that opens at `quote`. Braces in an interpolated string can contain strings. */
  private def stringEnd(text: String, quote: Int): Option[Int] =
    def named(i: Int): Boolean = i >= 0 && (text(i).isLetterOrDigit || text(i) == '_')
    val formatted = quote > 0 && text(quote - 1) == 'f' && !named(quote - 2)
    var depth = 0
    var idx = quote + 1
    while idx < text.length do
      text(idx) match
        case '"' if depth == 0 => return Some(idx + 1)
        case '"' =>
          stringEnd(text, idx) match
            case Some(end) => idx = end
            case None      => return None
        case '\\' if depth == 0                                       => idx += 2
        case '{' if formatted && depth == 0 && text.startsWith("{{", idx) => idx += 2
        case '{' if formatted =>
          depth += 1
          idx += 1
        case '}' if depth > 0 =>
          depth -= 1
          idx += 1
        case _ => idx += 1
    None

  /** Decodes the four digits after a `u` escape. Any further digits are ordinary text. */
  private def unicodeEscape(digits: String): String =
    if digits.length < 4 then sys.error("A '\\u' string escape needs four hexadecimal digits")
    Integer.parseInt(digits.take(4), 16).toChar.toString + digits.drop(4)

  def boolLiteral[$: P]: P[FlowLiteral] =
    P(("true" | "false").! ~ !CharIn("a-zA-Z0-9_")).map(s => FlowLiteral.Bool(s == "true"))

  def unitLiteral[$: P]: P[FlowLiteral] =
    P("unit" ~ !CharIn("a-zA-Z0-9_")).map(_ => FlowLiteral.Unit)

  /** Recognises a signed integer or decimal literal and chooses the narrowest numeric representation that fits. */
  def numberLiteral[$: P]: P[FlowLiteral] =
    P(("-".? ~ CharIn("0-9").rep(1) ~ ("." ~ CharIn("0-9").rep(1)).?).!).map { raw =>
      if raw.contains(".") then FlowLiteral.Float64(raw.toDouble)
      else
        val value = raw.toLong
        if value.isValidInt then FlowLiteral.Int32(value.toInt) else FlowLiteral.Int64(value)
    }

  // ───── types and ports ─────────────────────────────────────────────────────

  /** Parses any source type expression, including recursive syntax like `[int: 16]` and `list<files.Stat>`. */
  def typeName[$: P]: P[FormosaType] =
    P(listType | arrayType | functionType | ((ident ~ ("." ~ ident).?).! ~ typeArguments.?).map {
      case (name, None)       => toNamedOrScalarType(name)
      case (name, Some(args)) => FormosaType.Applied(name, args)
    })

  private def typeArguments[$: P]: P[List[FormosaType]] =
    P("<" ~ ws.rep ~ typeName.rep(1, sep = ws.rep ~ "," ~ ws.rep) ~ ws.rep ~ ">").map(_.toList)

  /** Parses the names in `struct Pair<A, B>`. */
  def typeParams[$: P]: P[List[String]] =
    P("<" ~ ws.rep ~ ident.rep(1, sep = ws.rep ~ "," ~ ws.rep) ~ ws.rep ~ ">").map(_.toList)

  /** Parses `(int, string) -> bool`. */
  private def functionType[$: P]: P[FormosaType] =
    P("(" ~ ws.rep ~ typeName.rep(sep = ws.rep ~ "," ~ ws.rep) ~ ws.rep ~ ")" ~ ws.rep ~ "->" ~ ws.rep ~ typeName)
      .map((inputs, output) => FormosaType.Function(inputs.toList, output))

  def listType[$: P]: P[FormosaType.ListOf] =
    P("list<" ~ ws.rep ~ typeName ~ ws.rep ~ ">").map(new FormosaType.ListOf(_))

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
    * `(Some(name), tpe)` or `(None, tpe)` respectively. When the name is absent the callable name is used as the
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
    case "html"   => FormosaType.Html
    case other    => FormosaType.Named(other)

  def indentWidth(content: String): Int = content.takeWhile(_ == ' ').length
