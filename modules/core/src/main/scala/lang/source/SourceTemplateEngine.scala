package lang.source

import lang.model.GeneratedCallableDef.Asset
import lang.model.flow.Flow.StructDef
import lang.model.{FormosaType, Port}

import scala.collection.mutable

object SourceTemplateEngine:
  private enum TemplateToken:
    case Literal(value: String)
    case Escaped(path: List[String])
    case Raw(path: List[String])
    case Json(path: List[String])

  def validateAsset(asset: Asset, structs: List[StructDef]): List[String] =
    parseTemplateTokens(asset.content) match
      case Left(message) => List(message)
      case Right(tokens) =>
        val structMap = structs.map(struct => struct.name -> struct).toMap
        tokens.flatMap {
          case TemplateToken.Literal(_)    => Nil
          case TemplateToken.Escaped(path) => validateAsset(asset, structMap, path)
          case TemplateToken.Raw(path) =>
            validatePath(path, asset.inputs, structMap)
              .flatMap(tpe =>
                Either.cond(
                  tpe == FormosaType.String,
                  (),
                  s"Asset '${asset.name}' raw placeholder '${path.mkString(".")}' must be string, got '${tpe.render}'"
                )
              )
              .left
              .toOption
              .toList
          case TemplateToken.Json(path) =>
            validatePath(path, asset.inputs, structMap)
              .flatMap(tpe => validateJsonType(tpe, structMap))
              .left
              .toOption
              .toList
        }

  def validateAsset(asset: Asset, structMap: Map[String, StructDef], path: List[String]): List[String] =
    validatePath(path, asset.inputs, structMap)
      .flatMap(formosaType =>
        Either.cond(
          formosaType == FormosaType.String,
          (),
          s"Asset '${asset.name}' placeholder '${path.mkString(".")}' must be string, got '${formosaType.render}'"
        )
      )
      .left
      .toOption
      .toList

  private def parseTemplate(content: String): Either[String, List[String]] =
    parseTemplateTokens(content).map(_.collect {
      case TemplateToken.Escaped(path) => path.mkString(".")
      case TemplateToken.Raw(path)     => path.mkString(".")
      case TemplateToken.Json(path)    => path.mkString(".")
    })

  private def parseTemplateTokens(content: String): Either[String, List[TemplateToken]] =
    val tokens = mutable.ListBuffer.empty[TemplateToken]
    var idx = 0
    while idx < content.length do
      val nextDouble = content.indexOf("{{", idx)
      if nextDouble < 0 then
        if idx < content.length then tokens += TemplateToken.Literal(content.substring(idx))
        idx = content.length
      else
        if nextDouble > idx then tokens += TemplateToken.Literal(content.substring(idx, nextDouble))
        if content.startsWith("{{{", nextDouble) then
          val end = content.indexOf("}}}", nextDouble + 3)
          if end < 0 then return Left("Unclosed raw asset placeholder")
          val inner = content.substring(nextDouble + 3, end).trim
          parsePath(inner) match
            case Left(error) => return Left(error)
            case Right(path) => tokens += TemplateToken.Raw(path)
          idx = end + 3
        else
          val end = content.indexOf("}}", nextDouble + 2)
          if end < 0 then return Left("Unclosed asset placeholder")
          val inner = content.substring(nextDouble + 2, end).trim
          if inner.startsWith("json ") then
            parsePath(inner.stripPrefix("json").trim) match
              case Left(error) => return Left(error)
              case Right(path) => tokens += TemplateToken.Json(path)
          else
            parsePath(inner) match
              case Left(error) => return Left(error)
              case Right(path) => tokens += TemplateToken.Escaped(path)
          idx = end + 2
    Right(tokens.toList)

  private val pathPattern = "^[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*$".r

  private def parsePath(text: String): Either[String, List[String]] =
    if text.isEmpty then Left("Empty asset placeholder")
    else if pathPattern.pattern.matcher(text).matches() then Right(text.split('.').toList)
    else Left(s"Invalid asset placeholder path '$text'")

  private def validatePath(
      path: List[String],
      inputs: List[Port],
      structMap: Map[String, StructDef]
  ): Either[String, FormosaType] =
    Either.cond(path.nonEmpty, (), "Asset placeholder path is empty").flatMap { _ =>
      inputs.find(_.name == path.head) match
        case None => Left(s"Unknown asset input '${path.head}'")
        case Some(root) =>
          path.tail.foldLeft[Either[String, FormosaType]](Right(root.tpe)) {
            case (Right(FormosaType.Named(structName)), field) =>
              structMap
                .get(structName)
                .flatMap(_.fields.find(_.name == field).map(_.tpe))
                .toRight(s"Struct '$structName' has no field '$field'")
            case (Right(other), field) =>
              Left(s"Cannot access field '$field' on non-struct type '${other.render}'")
            case (left @ Left(_), _) => left
          }
    }

  private def validateJsonType(tpe: FormosaType, structMap: Map[String, StructDef]): Either[String, Unit] =
    tpe match
      case FormosaType.Unit => Left("JSON serialization does not support unit")
      case FormosaType.Named(name) if !structMap.contains(name) =>
        Left(s"JSON serialization references unknown struct '$name'")
      case FormosaType.Named(name) =>
        structMap(name).fields.foldLeft[Either[String, Unit]](Right(())) { case (acc, field) =>
          acc.flatMap(_ => validateJsonType(field.tpe, structMap))
        }
      case FormosaType.Array(elementType, _) => validateJsonType(elementType, structMap)
      case _                                 => Right(())
