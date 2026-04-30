package lang.source.serialization

import lang.FormosaTypeMapping.{mapType, sanitizeTypeToken}
import lang.model.flow.Flow.StructDef
import lang.model.{FormosaType, GeneratedCallableDef}
import lang.source.WebSourceGenerator.{renderFmValueRuntimeSupport, renderStringBuilderSupport}
import prompt.CGenerationPrompt

import scala.collection.mutable

object JsonSerialization:
  def renderJsonEncoder(
      encoder: GeneratedCallableDef.DerivedEncoder,
      structs: List[StructDef],
      includeTypes: String
  ): String =
    val targetType = FormosaType.Named(encoder.targetType)
    val structMap = structs.map(struct => struct.name -> struct).toMap
    val cName = CGenerationPrompt.sanitizeName(encoder.name)
    val support = List(
      renderStringBuilderSupport,
      renderFmValueRuntimeSupport(includeParser = false),
      renderJsonAdapters(collectJsonTypes(List(targetType), structMap), structMap)
    ).filter(_.nonEmpty).mkString("\n\n")
    s"""|$includeTypes
        |#include <stdbool.h>
        |#include <stddef.h>
        |#include <stdint.h>
        |#include <stdio.h>
        |#include <stdlib.h>
        |#include <string.h>
        |
        |$support
        |
        |const char* $cName(${mapType(targetType)} in_value) {
        |  FmArena arena;
        |  fm_arena_init(&arena);
        |  FmValue* value = ${jsonBoxFunctionName(targetType)}(&arena, in_value);
        |  const char* json = fm_json_stringify(value);
        |  fm_arena_free(&arena);
        |  return json;
        |}""".stripMargin

  def renderJsonDecoder(
      decoder: GeneratedCallableDef.DerivedDecoder,
      structs: List[StructDef],
      includeTypes: String
  ): String =
    val targetType = FormosaType.Named(decoder.targetType)
    val resultType = FormosaType.Named(decoder.resultType)
    val structMap = structs.map(struct => struct.name -> struct).toMap
    val cName = CGenerationPrompt.sanitizeName(decoder.name)
    val support = List(
      renderStringBuilderSupport,
      renderFmValueRuntimeSupport(includeParser = true),
      renderJsonAdapters(collectJsonTypes(List(targetType), structMap), structMap)
    ).filter(_.nonEmpty).mkString("\n\n")
    s"""|$includeTypes
        |#include <stdbool.h>
        |#include <stddef.h>
        |#include <stdint.h>
        |#include <stdio.h>
        |#include <stdlib.h>
        |#include <string.h>
        |
        |$support
        |
        |${mapType(resultType)} $cName(const char* in_json) {
        |  ${mapType(resultType)} result;
        |  memset(&result, 0, sizeof(result));
        |  FmArena arena;
        |  fm_arena_init(&arena);
        |  char error[256] = {0};
        |  FmValue* root = fm_json_parse(&arena, in_json, error, sizeof(error));
        |  if (!root) {
        |    result.ok = false;
        |    result.error = __fm_json_strdup(error[0] ? error : "malformed JSON");
        |    fm_arena_free(&arena);
        |    return result;
        |  }
        |  if (!${jsonUnboxFunctionName(targetType)}(root, &result.value, error, sizeof(error))) {
        |    result.ok = false;
        |    result.error = __fm_json_strdup(error[0] ? error : "invalid JSON shape");
        |    fm_arena_free(&arena);
        |    return result;
        |  }
        |  result.ok = true;
        |  result.error = __fm_json_strdup("");
        |  fm_arena_free(&arena);
        |  return result;
        |}""".stripMargin

  def collectJsonTypes(types: Iterable[FormosaType], structMap: Map[String, StructDef]): List[FormosaType] =
    val seen = mutable.LinkedHashSet.empty[FormosaType]
    val visiting = mutable.Set.empty[FormosaType]

    def visit(tpe: FormosaType): Unit =
      if !seen.contains(tpe) && !visiting.contains(tpe) then
        visiting += tpe
        tpe match
          case FormosaType.Named(name) =>
            structMap.get(name).foreach(_.fields.foreach(field => visit(field.tpe)))
          case FormosaType.Array(elementType, _) =>
            visit(elementType)
          case _ => ()
        visiting -= tpe
        seen += tpe

    types.foreach(visit)
    seen.toList

  def jsonBoxFunctionName(tpe: FormosaType): String =
    s"__fm_box_${sanitizeTypeToken(tpe)}"

  def jsonUnboxFunctionName(tpe: FormosaType): String =
    s"__fm_unbox_${sanitizeTypeToken(tpe)}"

  def renderJsonAdapters(types: List[FormosaType], structMap: Map[String, StructDef]): String =
    types.map(tpe => renderJsonAdapter(tpe, structMap)).mkString("\n\n")

  def renderJsonAdapter(tpe: FormosaType, structMap: Map[String, StructDef]): String =
    val boxName = jsonBoxFunctionName(tpe)
    val unboxName = jsonUnboxFunctionName(tpe)
    val cType = mapType(tpe)
    val boxBody = tpe match
      case FormosaType.Int32 | FormosaType.Int64 | FormosaType.Float32 | FormosaType.Float64 =>
        "return fm_value_number(arena, (double)value);"
      case FormosaType.Bool =>
        "return fm_value_bool(arena, value);"
      case FormosaType.String =>
        "return fm_value_string(arena, value ? value : \"\");"
      case FormosaType.Bytes =>
        """|FmValue* arr = fm_value_array(arena);
           |  for (int64_t i = 0; i < value.len; ++i) {
           |    fm_array_add(arena, arr, fm_value_number(arena, (double)value.data[i]));
           |  }
           |  return arr;""".stripMargin
      case FormosaType.Named(name) =>
        val struct = structMap.getOrElse(name, sys.error(s"Unknown struct '$name' during JSON generation"))
        val lines = mutable.ListBuffer[String]("FmValue* obj = fm_value_object(arena);")
        struct.fields.foreach { field =>
          lines += s"""  fm_object_add(arena, obj, "${field.name}", ${jsonBoxFunctionName(
              field.tpe
            )}(arena, value.${field.name}));"""
        }
        lines += "  return obj;"
        lines.mkString("\n")
      case arrayType: FormosaType.Array =>
        s"""|FmValue* arr = fm_value_array(arena);
            |  for (int32_t i = 0; i < ${arrayType.size}; ++i) {
            |    fm_array_add(arena, arr, ${jsonBoxFunctionName(arrayType.elementType)}(arena, value.data[i]));
            |  }
            |  return arr;""".stripMargin
      case FormosaType.Unit =>
        sys.error("JSON serialization does not support unit")
    val unboxBody = tpe match
      case FormosaType.Int32 =>
        """|if (!value || value->kind != FM_VALUE_NUMBER) return fm_set_error(error, error_cap, "expected number");
           |  *out = (int32_t)value->as.number;
           |  return true;""".stripMargin
      case FormosaType.Int64 =>
        """|if (!value || value->kind != FM_VALUE_NUMBER) return fm_set_error(error, error_cap, "expected number");
           |  *out = (int64_t)value->as.number;
           |  return true;""".stripMargin
      case FormosaType.Float32 =>
        """|if (!value || value->kind != FM_VALUE_NUMBER) return fm_set_error(error, error_cap, "expected number");
           |  *out = (float)value->as.number;
           |  return true;""".stripMargin
      case FormosaType.Float64 =>
        """|if (!value || value->kind != FM_VALUE_NUMBER) return fm_set_error(error, error_cap, "expected number");
           |  *out = value->as.number;
           |  return true;""".stripMargin
      case FormosaType.Bool =>
        """|if (!value || value->kind != FM_VALUE_BOOL) return fm_set_error(error, error_cap, "expected bool");
           |  *out = value->as.boolean;
           |  return true;""".stripMargin
      case FormosaType.String =>
        """|if (!value || value->kind != FM_VALUE_STRING) return fm_set_error(error, error_cap, "expected string");
           |  *out = __fm_json_strdup(value->as.string ? value->as.string : "");
           |  if (!*out) return fm_set_error(error, error_cap, "allocation failed");
           |  return true;""".stripMargin
      case FormosaType.Bytes =>
        """|if (!value || value->kind != FM_VALUE_ARRAY) return fm_set_error(error, error_cap, "expected array");
           |  out->len = (int64_t)value->as.array.len;
           |  out->data = NULL;
           |  if (out->len > 0) {
           |    out->data = (uint8_t*)malloc((size_t)out->len);
           |    if (!out->data) return fm_set_error(error, error_cap, "allocation failed");
           |  }
           |  for (size_t i = 0; i < value->as.array.len; ++i) {
           |    FmValue* item = value->as.array.items[i];
           |    if (!item || item->kind != FM_VALUE_NUMBER || item->as.number < 0 || item->as.number > 255) {
           |      return fm_set_error(error, error_cap, "expected byte array");
           |    }
           |    out->data[i] = (uint8_t)item->as.number;
           |  }
           |  return true;""".stripMargin
      case FormosaType.Named(name) =>
        val struct = structMap.getOrElse(name, sys.error(s"Unknown struct '$name' during JSON generation"))
        val lines = mutable.ListBuffer[String](
          "if (!value || value->kind != FM_VALUE_OBJECT) return fm_set_error(error, error_cap, \"expected object\");",
          s"  *out = ($name){0};"
        )
        struct.fields.foreach { field =>
          lines += s"""  FmValue* field_${field.name} = fm_object_get(value, "${field.name}");"""
          lines += s"""  if (!field_${field.name}) return fm_set_error(error, error_cap, "missing field '${field.name}'");"""
          lines += s"""  if (!${jsonUnboxFunctionName(
              field.tpe
            )}(field_${field.name}, &out->${field.name}, error, error_cap)) return false;"""
        }
        lines += "  return true;"
        lines.mkString("\n")
      case arrayType: FormosaType.Array =>
        s"""|if (!value || value->kind != FM_VALUE_ARRAY) return fm_set_error(error, error_cap, "expected array");
            |  if (value->as.array.len != ${arrayType.size}) return fm_set_error(error, error_cap, "array length mismatch");
            |  for (size_t i = 0; i < ${arrayType.size}; ++i) {
            |    if (!${jsonUnboxFunctionName(
             arrayType.elementType
           )}(value->as.array.items[i], &out->data[i], error, error_cap)) return false;
            |  }
            |  return true;""".stripMargin
      case FormosaType.Unit =>
        sys.error("JSON decoding does not support unit")

    s"""|static FmValue* $boxName(FmArena* arena, $cType value) {
        |  ${boxBody.linesIterator.mkString("\n  ")}
        |}
        |
        |static bool $unboxName(FmValue* value, $cType* out, char* error, size_t error_cap) {
        |  ${unboxBody.linesIterator.mkString("\n  ")}
        |}""".stripMargin

  def validateJsonType(tpe: FormosaType, structMap: Map[String, StructDef]): Either[String, Unit] =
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

  def renderJsonBaseSupport: String =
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
