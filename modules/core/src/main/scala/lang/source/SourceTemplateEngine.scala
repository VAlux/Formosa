package lang.source

import lang.model.GeneratedCallableDef.Asset
import lang.model.flow.Flow.StructDef
import lang.model.{AssetReferences, FormosaType, Port}
import lang.source.TemplateScanner.Start

import scala.collection.mutable.ListBuffer

/** One step in writing a template. Each part already has the right escaping for its context. */
enum TemplatePart:
  case Text(value: String)

  /** A string, number or bool, escaped for HTML. */
  case Escaped(path: List[String], tpe: FormosaType)

  /** A string that can choose the scheme of a link, so it's checked at run time and then escaped. */
  case Link(path: List[String])

  /** An `html` value, or a list of them. */
  case Markup(path: List[String], list: Boolean)

  /** Encoded as JSON. Scripts read it directly, and HTML needs its quotes escaped. */
  case Json(path: List[String], tpe: FormosaType, escaped: Boolean)

final case class TemplateProblem(message: String, offset: Int)

/** Turns a template with placeholders into parts to write, or reports what is unsafe. */
object SourceTemplateEngine:
  private enum Token:
    case Text(value: String)
    case Value(path: List[String])
    case Json(path: List[String])
    case Reference(name: String)

  private val pathPattern = "[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*".r

  /** Style and script files start in their own language. Everything else is HTML. */
  private def start(path: String): Start =
    path.drop(path.lastIndexOf('.') + 1).toLowerCase match
      case "js" | "mjs" => Start.Script
      case "css"        => Start.Style
      case _            => Start.Html

  def isHtml(path: String): Boolean = start(path) == Start.Html

  def compile(asset: Asset, structs: List[StructDef]): Either[List[TemplateProblem], List[TemplatePart]] =
    tokens(asset.content).left.map(List(_)).flatMap { tokens =>
      val structMap = structs.map(struct => struct.name -> struct).toMap
      val language = start(asset.path)
      val scanner = TemplateScanner(language)
      val problems = ListBuffer.empty[TemplateProblem]
      val parts = tokens.flatMap { (token, offset) =>
        def part(value: Either[String, TemplatePart]): Option[TemplatePart] =
          scanner.value()
          value.left.foreach(message => problems += TemplateProblem(message, offset))
          value.toOption
        token match
          case Token.Reference(name) =>
            asset.references.get(name) match
              case Some(content) =>
                // Problems inside the included asset point to the reference.
                scanner.text(content).foreach((message, _) => problems += TemplateProblem(message, offset))
                Some(TemplatePart.Text(content))
              case None =>
                problems += TemplateProblem(s"Unknown static asset '$name'", offset)
                None
          case Token.Text(value) =>
            scanner.text(value).foreach((message, at) => problems += TemplateProblem(message, offset + at))
            Some(TemplatePart.Text(value))
          case Token.Value(path) =>
            part(typeAt(path, asset.inputs, structMap).flatMap(insert(path, _, scanner.context)))
          case Token.Json(path) =>
            part(typeAt(path, asset.inputs, structMap).flatMap(json(path, _, scanner.context, language, structMap)))
      }
      scanner.unfinished.foreach { reason =>
        problems += TemplateProblem(s"The template ends too early, because $reason", asset.content.stripTrailing.length)
      }
      if problems.isEmpty then Right(parts) else Left(problems.toList)
    }

  private def insert(path: List[String], tpe: FormosaType, context: TemplateContext): Either[String, TemplatePart] =
    val name = path.mkString(".")
    val list = tpe == FormosaType.ListOf(FormosaType.Html)
    context match
      case TemplateContext.Closed(place) => Left(s"Values can't be used $place")
      case TemplateContext.Script        => Left(s"A script needs {{json $name}} instead of {{ $name }}")
      case TemplateContext.Text if list || tpe == FormosaType.Html => Right(TemplatePart.Markup(path, list))
      case _ if list || tpe == FormosaType.Html =>
        val place = context match
          case TemplateContext.PlainText(element) => s"inside <$element>"
          case _                                  => "in an attribute"
        Left(s"'$name' is ${tpe.render}, which can't be used $place. Use string")
      case _ if !scalars(tpe) =>
        Left(s"'$name' must be string, a number, bool, html or list<html>, found ${tpe.render}")
      case TemplateContext.Link(true) if tpe == FormosaType.String => Right(TemplatePart.Link(path))
      case _                                                       => Right(TemplatePart.Escaped(path, tpe))

  private val scalars: Set[FormosaType] = FormosaType.scalarTypes - FormosaType.Unit

  private def json(
      path: List[String],
      tpe: FormosaType,
      context: TemplateContext,
      language: Start,
      structs: Map[String, StructDef]
  ): Either[String, TemplatePart] =
    context match
      case TemplateContext.Closed(place) => Left(s"Values can't be used $place")
      case TemplateContext.Link(_)       => Left("JSON can't be used in a link")
      case _ =>
        jsonProblem(tpe, structs).toLeft(TemplatePart.Json(path, tpe, escaped = context != TemplateContext.Script))

  /** Splits a template into fixed text and placeholders, each with its offset. */
  private def tokens(content: String): Either[TemplateProblem, List[(Token, Int)]] =
    val tokens = ListBuffer.empty[(Token, Int)]
    var idx = 0
    while idx < content.length do
      val open = content.indexOf("{{", idx) match
        case -1 => content.length
        case i  => i
      if open > idx then tokens += Token.Text(content.substring(idx, open)) -> idx
      idx = open
      if open < content.length then
        def problem(message: String) = Left(TemplateProblem(message, open))
        if content.startsWith("{{{", open) then
          return problem("'{{{ }}}' was removed. Write {{ value }} and give the value the type html, using trustedHtml")
        val close = content.indexOf("}}", open)
        if close < 0 then return problem("This placeholder has no closing '}}'")
        val inner = content.substring(open + 2, close).trim
        val reference = AssetReferences.inner.findFirstMatchIn(inner).filter(_.matched == inner).map(_.group(1))
        val path = if inner.startsWith("json ") then inner.drop(5).trim else inner
        if reference.isEmpty && !pathPattern.matches(path) then
          return problem(s"Expected a name such as {{ title }} or {{ user.name }}, found '$inner'")
        val names = path.split('.').toList
        val token = reference match
          case Some(name)              => Token.Reference(name)
          case None if path eq inner => Token.Value(names)
          case None                    => Token.Json(names)
        tokens += token -> open
        idx = close + 2
    Right(tokens.toList)

  private def typeAt(
      path: List[String],
      inputs: List[Port],
      structs: Map[String, StructDef]
  ): Either[String, FormosaType] =
    inputs.find(_.name == path.head).toRight(s"Unknown asset input '${path.head}'").flatMap { root =>
      path.tail.foldLeft[Either[String, FormosaType]](Right(root.tpe)) {
        case (Right(FormosaType.Named(id)), field) =>
          structs
            .get(id)
            .flatMap(_.fields.find(_.name == field).map(_.tpe))
            .toRight(s"Struct '$id' has no field '$field'")
        case (Right(other), field) => Left(s"Can't read field '$field' of ${other.render}")
        case (failed, _)           => failed
      }
    }

  private def jsonProblem(tpe: FormosaType, structs: Map[String, StructDef]): Option[String] = tpe match
    case FormosaType.Unit                 => Some("JSON doesn't support unit")
    case FormosaType.Html                 => Some("JSON doesn't support html. Use string")
    case FormosaType.Named(id)            => structs.get(id).flatMap(_.fields.flatMap(f => jsonProblem(f.tpe, structs)).headOption)
    case FormosaType.Array(elementType, _) => jsonProblem(elementType, structs)
    case FormosaType.ListOf(elementType)  => jsonProblem(elementType, structs)
    case _                                => None
