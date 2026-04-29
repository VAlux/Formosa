package lang.source

import lang.FormosaTypeMapping.{mapType, sanitizeTypeToken}
import lang.model.GeneratedCallableDef
import lang.model.flow.Flow.StructDef
import lang.model.{FormosaType, Port}
import prompt.CGenerationPrompt

import java.nio.charset.StandardCharsets
import scala.collection.mutable

/** Deterministic C generation for file-backed web assets, templates, and JSON serialization intrinsics. */
object WebSourceGenerator:
  private enum TemplateToken:
    case Literal(value: String)
    case Escaped(path: List[String])
    case Raw(path: List[String])
    case Json(path: List[String])

  def validateTemplate(template: GeneratedCallableDef.Template, structs: List[StructDef]): List[String] =
    parseTemplate(template.content) match
      case Left(message) => List(message)
      case Right(tokens) =>
        val structMap = structs.map(struct => struct.name -> struct).toMap
        tokens.flatMap {
          case TemplateToken.Literal(_) => Nil
          case TemplateToken.Escaped(path) =>
            validatePath(path, template.inputs, structMap).flatMap { tpe =>
              Either.cond(
                tpe == FormosaType.String,
                (),
                s"Template '${template.name}' placeholder '${path.mkString(".")}' must be string, got '${tpe.render}'"
              )
            }.left.toOption.toList
          case TemplateToken.Raw(path) =>
            validatePath(path, template.inputs, structMap).flatMap { tpe =>
              Either.cond(
                tpe == FormosaType.String,
                (),
                s"Template '${template.name}' raw placeholder '${path.mkString(".")}' must be string, got '${tpe.render}'"
              )
            }.left.toOption.toList
          case TemplateToken.Json(path) =>
            validatePath(path, template.inputs, structMap).flatMap(tpe => validateJsonType(tpe, structMap)).left.toOption.toList
        }

  def renderGeneratedCallable(
      generated: GeneratedCallableDef,
      structs: List[StructDef],
      includeTypes: String
  ): String =
    generated match
      case asset: GeneratedCallableDef.Asset       => renderAsset(asset)
      case template: GeneratedCallableDef.Template => renderTemplate(template, structs, includeTypes)

  def renderJsonSupport(types: Iterable[FormosaType], structs: List[StructDef]): String =
    val requested = types.toList.distinct
    if requested.isEmpty then ""
    else
      val structMap = structs.map(struct => struct.name -> struct).toMap
      val allTypes = collectJsonTypes(requested, structMap)
      List(
        "#include <stdbool.h>\n#include <stddef.h>\n#include <stdint.h>\n#include <stdio.h>\n#include <stdlib.h>\n#include <string.h>",
        renderStringBuilderSupport,
        renderJsonBaseSupport,
        renderJsonTypeFunctions(allTypes, structMap)
      )
        .filter(_.nonEmpty)
        .mkString("\n\n") + "\n"

  def jsonValueFunctionName(tpe: FormosaType): String =
    s"__fm_to_json_${sanitizeTypeToken(tpe)}"

  def jsonAppendFunctionName(tpe: FormosaType): String =
    s"__fm_json_append_${sanitizeTypeToken(tpe)}"

  private def renderAsset(asset: GeneratedCallableDef.Asset): String =
    val cName = CGenerationPrompt.sanitizeName(asset.name)
    val literal =
      cStringLiteralChunks(asset.content) match
        case Nil          => "\"\""
        case chunk :: Nil => s""""$chunk""""
        case chunks       => chunks.map(chunk => s""""$chunk"""").mkString("\n    ")
    s"""|#include <stdint.h>
        |
        |const char* $cName(void) {
        |  return $literal;
        |}""".stripMargin

  private def renderTemplate(template: GeneratedCallableDef.Template, structs: List[StructDef], includeTypes: String): String =
    val tokens = parseTemplate(template.content).fold(message => sys.error(message), identity)
    val structMap = structs.map(struct => struct.name -> struct).toMap
    val jsonTypes = tokens.collect { case TemplateToken.Json(path) => resolvePathType(path, template.inputs, structMap) }
    val needsHtmlEscaping = tokens.exists {
      case TemplateToken.Escaped(_) => true
      case _                        => false
    }
    val support =
      List(
        renderStringBuilderSupport,
        Option.when(needsHtmlEscaping)(renderHtmlEscapeSupport).getOrElse(""),
        Option.when(jsonTypes.nonEmpty)(renderJsonBaseSupport).getOrElse(""),
        Option.when(jsonTypes.nonEmpty)(renderJsonTypeFunctions(collectJsonTypes(jsonTypes, structMap), structMap)).getOrElse("")
      ).filter(_.nonEmpty).mkString("\n\n")
    val cName = CGenerationPrompt.sanitizeName(template.name)
    val params =
      if template.inputs.isEmpty then "void"
      else template.inputs.map(port => s"${mapType(port.tpe)} in_${port.name}").mkString(", ")
    val bodyLines = tokens.flatMap {
      case TemplateToken.Literal(value) => appendLiteralLines("&__fm_sb", value)
      case TemplateToken.Escaped(path) =>
        List(s"__fm_sb_append_html_escaped(&__fm_sb, ${renderPath(path)});")
      case TemplateToken.Raw(path) =>
        List(s"__fm_sb_append(&__fm_sb, ${renderPath(path)});")
      case TemplateToken.Json(path) =>
        val tpe = resolvePathType(path, template.inputs, structMap)
        List(s"${jsonAppendFunctionName(tpe)}(&__fm_sb, ${renderPath(path)});")
    }
    s"""|$includeTypes
        |#include <stdbool.h>
        |#include <stdint.h>
        |#include <stdio.h>
        |#include <stdlib.h>
        |#include <string.h>
        |
        |$support
        |
        |const char* $cName($params) {
        |  __fm_string_builder __fm_sb;
        |  __fm_sb_init(&__fm_sb);
        |  ${bodyLines.mkString("\n  ")}
        |  return __fm_sb_finish(&__fm_sb);
        |}""".stripMargin

  private def parseTemplate(content: String): Either[String, List[TemplateToken]] =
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
          if end < 0 then return Left("Unclosed raw template placeholder")
          val inner = content.substring(nextDouble + 3, end).trim
          parsePath(inner) match
            case Left(error) => return Left(error)
            case Right(path) => tokens += TemplateToken.Raw(path)
          idx = end + 3
        else
          val end = content.indexOf("}}", nextDouble + 2)
          if end < 0 then return Left("Unclosed template placeholder")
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
    if text.isEmpty then Left("Empty template placeholder")
    else
      if pathPattern.pattern.matcher(text).matches() then Right(text.split('.').toList)
      else Left(s"Invalid template placeholder path '$text'")

  private def validatePath(
      path: List[String],
      inputs: List[Port],
      structMap: Map[String, StructDef]
  ): Either[String, FormosaType] =
    Either.cond(path.nonEmpty, (), "Template placeholder path is empty").flatMap { _ =>
      inputs.find(_.name == path.head) match
        case None => Left(s"Unknown template input '${path.head}'")
        case Some(root) =>
          path.tail.foldLeft[Either[String, FormosaType]](Right(root.tpe)) {
            case (Right(FormosaType.Named(structName)), fieldName) =>
              structMap
                .get(structName)
                .flatMap(_.fields.find(_.name == fieldName).map(_.tpe))
                .toRight(s"Struct '$structName' has no field '$fieldName'")
            case (Right(other), fieldName) =>
              Left(s"Cannot access field '$fieldName' on non-struct type '${other.render}'")
            case (left @ Left(_), _) => left
          }
      }

  private def resolvePathType(path: List[String], inputs: List[Port], structMap: Map[String, StructDef]): FormosaType =
    validatePath(path, inputs, structMap).fold(message => sys.error(message), identity)

  private def renderPath(path: List[String]): String =
    path.tail.foldLeft(s"in_${path.head}")((expr, field) => s"($expr).$field")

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
      case _                                => Right(())

  private def collectJsonTypes(types: Iterable[FormosaType], structMap: Map[String, StructDef]): List[FormosaType] =
    val seen = mutable.LinkedHashSet.empty[FormosaType]
    def visit(tpe: FormosaType): Unit =
      if !seen.contains(tpe) then
        seen += tpe
        tpe match
          case FormosaType.Named(name) =>
            structMap.get(name).foreach(_.fields.foreach(field => visit(field.tpe)))
          case FormosaType.Array(elementType, _) =>
            visit(elementType)
          case _ => ()
    types.foreach(visit)
    seen.toList.reverse

  private def renderJsonTypeFunctions(types: List[FormosaType], structMap: Map[String, StructDef]): String =
    types.map(renderJsonTypeFunction(_, structMap)).mkString("\n\n")

  private def renderJsonTypeFunction(tpe: FormosaType, structMap: Map[String, StructDef]): String =
    val appendName = jsonAppendFunctionName(tpe)
    val valueName = jsonValueFunctionName(tpe)
    val cType = mapType(tpe)
    val appendBody = tpe match
      case FormosaType.Int32 =>
        """char __fm_tmp[32];
          |  snprintf(__fm_tmp, sizeof(__fm_tmp), "%d", value);
          |  __fm_sb_append(sb, __fm_tmp);""".stripMargin
      case FormosaType.Int64 =>
        """char __fm_tmp[32];
          |  snprintf(__fm_tmp, sizeof(__fm_tmp), "%lld", (long long)value);
          |  __fm_sb_append(sb, __fm_tmp);""".stripMargin
      case FormosaType.Float32 =>
        """char __fm_tmp[64];
          |  snprintf(__fm_tmp, sizeof(__fm_tmp), "%.9g", (double)value);
          |  __fm_sb_append(sb, __fm_tmp);""".stripMargin
      case FormosaType.Float64 =>
        """char __fm_tmp[64];
          |  snprintf(__fm_tmp, sizeof(__fm_tmp), "%.17g", value);
          |  __fm_sb_append(sb, __fm_tmp);""".stripMargin
      case FormosaType.String =>
        "__fm_json_append_escaped_string(sb, value);"
      case FormosaType.Bool =>
        """__fm_sb_append(sb, value ? "true" : "false");"""
      case FormosaType.Bytes =>
        """__fm_sb_append_char(sb, '[');
          |  for (int64_t __fm_i = 0; __fm_i < value.len; ++__fm_i) {
          |    if (__fm_i > 0) __fm_sb_append_char(sb, ',');
          |    char __fm_tmp[8];
          |    snprintf(__fm_tmp, sizeof(__fm_tmp), "%u", (unsigned int)value.data[__fm_i]);
          |    __fm_sb_append(sb, __fm_tmp);
          |  }
          |  __fm_sb_append_char(sb, ']');""".stripMargin
      case FormosaType.Named(name) =>
        val struct = structMap.getOrElse(name, sys.error(s"Unknown struct '$name' during JSON generation"))
        val lines = mutable.ListBuffer[String]("__fm_sb_append_char(sb, '{');")
        struct.fields.zipWithIndex.foreach { case (field, idx) =>
          if idx > 0 then lines += "__fm_sb_append_char(sb, ',');"
          lines ++= appendLiteralLines("sb", "\"" + field.name + "\":")
          lines += s"${jsonAppendFunctionName(field.tpe)}(sb, value.${field.name});"
        }
        lines += "__fm_sb_append_char(sb, '}');"
        lines.mkString("\n  ")
      case arrayType: FormosaType.Array =>
        val lines = mutable.ListBuffer[String]("__fm_sb_append_char(sb, '[');")
        lines += s"for (int32_t __fm_i = 0; __fm_i < ${arrayType.size}; ++__fm_i) {"
        lines += "  if (__fm_i > 0) __fm_sb_append_char(sb, ',');"
        lines += s"  ${jsonAppendFunctionName(arrayType.elementType)}(sb, value.data[__fm_i]);"
        lines += "}"
        lines += "__fm_sb_append_char(sb, ']');"
        lines.mkString("\n  ")
      case FormosaType.Unit =>
        sys.error("JSON serialization does not support unit")
    s"""|static void $appendName(__fm_string_builder* sb, $cType value) {
        |  ${appendBody.linesIterator.mkString("\n  ")}
        |}
        |
        |static const char* $valueName($cType value) {
        |  __fm_string_builder sb;
        |  __fm_sb_init(&sb);
        |  $appendName(&sb, value);
        |  return __fm_sb_finish(&sb);
        |}""".stripMargin

  private def renderStringBuilderSupport: String =
    """|typedef struct {
       |  char* data;
       |  size_t len;
       |  size_t cap;
       |} __fm_string_builder;
       |
       |static void __fm_sb_init(__fm_string_builder* sb) {
       |  sb->cap = 128;
       |  sb->len = 0;
       |  sb->data = (char*)malloc(sb->cap);
       |  if (!sb->data) abort();
       |  sb->data[0] = '\0';
       |}
       |
       |static void __fm_sb_reserve(__fm_string_builder* sb, size_t extra) {
       |  size_t needed = sb->len + extra + 1;
       |  if (needed <= sb->cap) return;
       |  while (sb->cap < needed) sb->cap *= 2;
       |  char* next = (char*)realloc(sb->data, sb->cap);
       |  if (!next) abort();
       |  sb->data = next;
       |}
       |
       |static void __fm_sb_append_len(__fm_string_builder* sb, const char* text, size_t len) {
       |  if (!text || len == 0) return;
       |  __fm_sb_reserve(sb, len);
       |  memcpy(sb->data + sb->len, text, len);
       |  sb->len += len;
       |  sb->data[sb->len] = '\0';
       |}
       |
       |static void __fm_sb_append(__fm_string_builder* sb, const char* text) {
       |  if (!text) return;
       |  __fm_sb_append_len(sb, text, strlen(text));
       |}
       |
       |static void __fm_sb_append_char(__fm_string_builder* sb, char ch) {
       |  __fm_sb_reserve(sb, 1);
       |  sb->data[sb->len++] = ch;
       |  sb->data[sb->len] = '\0';
       |}
       |
       |static const char* __fm_sb_finish(__fm_string_builder* sb) {
       |  __fm_sb_reserve(sb, 0);
       |  sb->data[sb->len] = '\0';
       |  return sb->data;
       |}""".stripMargin

  private def renderHtmlEscapeSupport: String =
    """|static void __fm_sb_append_html_escaped(__fm_string_builder* sb, const char* text) {
       |  if (!text) return;
       |  for (const unsigned char* p = (const unsigned char*)text; *p; ++p) {
       |    switch (*p) {
       |      case '&': __fm_sb_append(sb, "&amp;"); break;
       |      case '<': __fm_sb_append(sb, "&lt;"); break;
       |      case '>': __fm_sb_append(sb, "&gt;"); break;
       |      case '"': __fm_sb_append(sb, "&quot;"); break;
       |      case '\'': __fm_sb_append(sb, "&#39;"); break;
       |      default: __fm_sb_append_char(sb, (char)*p); break;
       |    }
       |  }
       |}""".stripMargin

  private def renderJsonBaseSupport: String =
    """|static void __fm_json_append_escaped_string(__fm_string_builder* sb, const char* text) {
       |  __fm_sb_append_char(sb, '"');
       |  if (text) {
       |    for (const unsigned char* p = (const unsigned char*)text; *p; ++p) {
       |      switch (*p) {
       |        case '"': __fm_sb_append(sb, "\\\""); break;
       |        case '\\': __fm_sb_append(sb, "\\\\"); break;
       |        case '\n': __fm_sb_append(sb, "\\n"); break;
       |        case '\r': __fm_sb_append(sb, "\\r"); break;
       |        case '\t': __fm_sb_append(sb, "\\t"); break;
       |        default:
       |          if (*p < 0x20) {
       |            char tmp[8];
       |            snprintf(tmp, sizeof(tmp), "\\u%04x", (unsigned int)*p);
       |            __fm_sb_append(sb, tmp);
       |          } else {
       |            __fm_sb_append_char(sb, (char)*p);
       |          }
       |      }
       |    }
       |  }
       |  __fm_sb_append_char(sb, '"');
       |}""".stripMargin

  private def appendLiteralLines(builderExpr: String, value: String): List[String] =
    cStringLiteralChunks(value).map(chunk => s"""__fm_sb_append($builderExpr, "$chunk");""")

  private def cStringLiteralChunks(value: String, maxRawBytes: Int = 3000): List[String] =
    if value.isEmpty then Nil
    else
      val bytes = value.getBytes(StandardCharsets.UTF_8)
      bytes.grouped(maxRawBytes).map(chunk => escapeCStringBytes(chunk)).toList

  private def escapeCStringBytes(bytes: Array[Byte]): String =
    bytes
      .map(_ & 0xff)
      .map {
        case 0x08 => "\\b"
        case 0x09 => "\\t"
        case 0x0a => "\\n"
        case 0x0c => "\\f"
        case 0x0d => "\\r"
        case 0x22 => "\\\""
        case 0x5c => "\\\\"
        case b if b >= 0x20 && b <= 0x7e => b.toChar.toString
        case b                           => f"\\x$b%02x"
      }
      .mkString
