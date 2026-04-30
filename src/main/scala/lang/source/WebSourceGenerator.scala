package lang.source

import lang.FormosaTypeMapping.{mapType, sanitizeTypeToken}
import lang.model.GeneratedCallableDef.*
import lang.model.flow.Flow.StructDef
import lang.model.{DeriveFormat, FormosaType, GeneratedCallableDef, Port}
import lang.source.serialization.JsonSerialization
import prompt.CGenerationPrompt

import java.nio.charset.StandardCharsets
import scala.collection.mutable

/** Deterministic C generation for file-backed web assets and derived callables. */
object WebSourceGenerator:
  private enum TemplateToken:
    case Literal(value: String)
    case Escaped(path: List[String])
    case Raw(path: List[String])
    case Json(path: List[String])

  def validateAsset(asset: Asset, structs: List[StructDef]): List[String] =
    parseTemplate(asset.content) match
      case Left(message) => List(message)
      case Right(tokens) =>
        val structMap = structs.map(struct => struct.name -> struct).toMap
        tokens.flatMap {
          case TemplateToken.Literal(_) => Nil
          case TemplateToken.Escaped(path) =>
            validatePath(path, asset.inputs, structMap)
              .flatMap { tpe =>
                Either.cond(
                  tpe == FormosaType.String,
                  (),
                  s"Asset '${asset.name}' placeholder '${path.mkString(".")}' must be string, got '${tpe.render}'"
                )
              }
              .left
              .toOption
              .toList
          case TemplateToken.Raw(path) =>
            validatePath(path, asset.inputs, structMap)
              .flatMap { tpe =>
                Either.cond(
                  tpe == FormosaType.String,
                  (),
                  s"Asset '${asset.name}' raw placeholder '${path.mkString(".")}' must be string, got '${tpe.render}'"
                )
              }
              .left
              .toOption
              .toList
          case TemplateToken.Json(path) =>
            validatePath(path, asset.inputs, structMap)
              .flatMap(tpe => JsonSerialization.validateJsonType(tpe, structMap))
              .left
              .toOption
              .toList
        }

  def renderGeneratedCallable(
      generated: GeneratedCallableDef,
      structs: List[StructDef],
      includeTypes: String
  ): String =
    generated match
      case asset: Asset if asset.templated => renderTemplatedAsset(asset, structs, includeTypes)
      case asset: Asset                    => renderAsset(asset)
      case encoder: DerivedEncoder if encoder.format == DeriveFormat.Json =>
        JsonSerialization.renderJsonEncoder(encoder, structs, includeTypes)
      case decoder: DerivedDecoder if decoder.format == DeriveFormat.Json =>
        JsonSerialization.renderJsonDecoder(decoder, structs, includeTypes)
      case other =>
        sys.error(s"Unsupported generated derive format '${other.path}'")

  private def renderAsset(asset: Asset): String =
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

  private def renderTemplatedAsset(
      asset: Asset,
      structs: List[StructDef],
      includeTypes: String
  ): String =
    val tokens = parseTemplate(asset.content).fold(message => sys.error(message), identity)
    val structMap = structs.map(struct => struct.name -> struct).toMap
    val jsonTypes = tokens.collect { case TemplateToken.Json(path) => resolvePathType(path, asset.inputs, structMap) }
    val needsHtmlEscaping = tokens.exists {
      case TemplateToken.Escaped(_) => true
      case _                        => false
    }
    val support =
      List(
        renderStringBuilderSupport,
        Option.when(needsHtmlEscaping)(renderHtmlEscapeSupport).getOrElse(""),
        Option.when(jsonTypes.nonEmpty)(renderFmValueRuntimeSupport(includeParser = false)).getOrElse(""),
        Option
          .when(jsonTypes.nonEmpty)(
            JsonSerialization.renderJsonAdapters(JsonSerialization.collectJsonTypes(jsonTypes, structMap), structMap)
          )
          .getOrElse("")
      ).filter(_.nonEmpty).mkString("\n\n")
    val cName = CGenerationPrompt.sanitizeName(asset.name)
    val params =
      if asset.inputs.isEmpty then "void"
      else asset.inputs.map(port => s"${mapType(port.tpe)} in_${port.name}").mkString(", ")
    val bodyLines = tokens.flatMap {
      case TemplateToken.Literal(value) => appendLiteralLines("&__fm_sb", value)
      case TemplateToken.Escaped(path) =>
        List(s"__fm_sb_append_html_escaped(&__fm_sb, ${renderPath(path)});")
      case TemplateToken.Raw(path) =>
        List(s"__fm_sb_append(&__fm_sb, ${renderPath(path)});")
      case TemplateToken.Json(path) =>
        val tpe = resolvePathType(path, asset.inputs, structMap)
        List(
          "{",
          "  FmArena __fm_json_arena;",
          "  fm_arena_init(&__fm_json_arena);",
          s"  FmValue* __fm_json_value = ${JsonSerialization.jsonBoxFunctionName(tpe)}(&__fm_json_arena, ${renderPath(path)});",
          "  const char* __fm_json_text = fm_json_stringify(__fm_json_value);",
          "  __fm_sb_append(&__fm_sb, __fm_json_text);",
          "  free((void*)__fm_json_text);",
          "  fm_arena_free(&__fm_json_arena);",
          "}"
        )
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

  def renderStringBuilderSupport: String =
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

  def renderFmValueRuntimeSupport(includeParser: Boolean): String =
    val parser =
      if !includeParser then ""
      else """
          |
          |typedef struct {
          |  const char* input;
          |  size_t pos;
          |  FmArena* arena;
          |  char* error;
          |  size_t error_cap;
          |} FmJsonParser;
          |
          |static void fm_json_skip_ws(FmJsonParser* p) {
          |  while (p->input[p->pos] == ' ' || p->input[p->pos] == '\n' || p->input[p->pos] == '\r' || p->input[p->pos] == '\t') p->pos++;
          |}
          |
          |static bool fm_json_match(FmJsonParser* p, const char* text) {
          |  size_t len = strlen(text);
          |  if (strncmp(p->input + p->pos, text, len) == 0) {
          |    p->pos += len;
          |    return true;
          |  }
          |  return false;
          |}
          |
          |static char* fm_json_parse_string_raw(FmJsonParser* p) {
          |  if (p->input[p->pos] != '"') {
          |    fm_set_error(p->error, p->error_cap, "expected string");
          |    return NULL;
          |  }
          |  p->pos++;
          |  __fm_string_builder sb;
          |  __fm_sb_init(&sb);
          |  while (p->input[p->pos] && p->input[p->pos] != '"') {
          |    unsigned char ch = (unsigned char)p->input[p->pos++];
          |    if (ch == '\\') {
          |      char esc = p->input[p->pos++];
          |      switch (esc) {
          |        case '"': __fm_sb_append_char(&sb, '"'); break;
          |        case '\\': __fm_sb_append_char(&sb, '\\'); break;
          |        case '/': __fm_sb_append_char(&sb, '/'); break;
          |        case 'b': __fm_sb_append_char(&sb, '\b'); break;
          |        case 'f': __fm_sb_append_char(&sb, '\f'); break;
          |        case 'n': __fm_sb_append_char(&sb, '\n'); break;
          |        case 'r': __fm_sb_append_char(&sb, '\r'); break;
          |        case 't': __fm_sb_append_char(&sb, '\t'); break;
          |        case 'u':
          |          for (int i = 0; i < 4 && p->input[p->pos]; ++i) p->pos++;
          |          __fm_sb_append_char(&sb, '?');
          |          break;
          |        default:
          |          free((void*)__fm_sb_finish(&sb));
          |          fm_set_error(p->error, p->error_cap, "invalid string escape");
          |          return NULL;
          |      }
          |    } else {
          |      if (ch < 0x20) {
          |        free((void*)__fm_sb_finish(&sb));
          |        fm_set_error(p->error, p->error_cap, "invalid string control character");
          |        return NULL;
          |      }
          |      __fm_sb_append_char(&sb, (char)ch);
          |    }
          |  }
          |  if (p->input[p->pos] != '"') {
          |    free((void*)__fm_sb_finish(&sb));
          |    fm_set_error(p->error, p->error_cap, "unterminated string");
          |    return NULL;
          |  }
          |  p->pos++;
          |  const char* tmp = __fm_sb_finish(&sb);
          |  char* out = fm_arena_strdup(p->arena, tmp);
          |  free((void*)tmp);
          |  return out;
          |}
          |
          |static FmValue* fm_json_parse_value_internal(FmJsonParser* p);
          |
          |static FmValue* fm_json_parse_array(FmJsonParser* p) {
          |  p->pos++;
          |  FmValue* arr = fm_value_array(p->arena);
          |  fm_json_skip_ws(p);
          |  if (p->input[p->pos] == ']') {
          |    p->pos++;
          |    return arr;
          |  }
          |  while (p->input[p->pos]) {
          |    FmValue* item = fm_json_parse_value_internal(p);
          |    if (!item) return NULL;
          |    fm_array_add(p->arena, arr, item);
          |    fm_json_skip_ws(p);
          |    if (p->input[p->pos] == ']') {
          |      p->pos++;
          |      return arr;
          |    }
          |    if (p->input[p->pos] != ',') {
          |      fm_set_error(p->error, p->error_cap, "expected array comma");
          |      return NULL;
          |    }
          |    p->pos++;
          |  }
          |  fm_set_error(p->error, p->error_cap, "unterminated array");
          |  return NULL;
          |}
          |
          |static FmValue* fm_json_parse_object(FmJsonParser* p) {
          |  p->pos++;
          |  FmValue* obj = fm_value_object(p->arena);
          |  fm_json_skip_ws(p);
          |  if (p->input[p->pos] == '}') {
          |    p->pos++;
          |    return obj;
          |  }
          |  while (p->input[p->pos]) {
          |    fm_json_skip_ws(p);
          |    char* key = fm_json_parse_string_raw(p);
          |    if (!key) return NULL;
          |    fm_json_skip_ws(p);
          |    if (p->input[p->pos] != ':') {
          |      fm_set_error(p->error, p->error_cap, "expected object colon");
          |      return NULL;
          |    }
          |    p->pos++;
          |    FmValue* item = fm_json_parse_value_internal(p);
          |    if (!item) return NULL;
          |    fm_object_add(p->arena, obj, key, item);
          |    fm_json_skip_ws(p);
          |    if (p->input[p->pos] == '}') {
          |      p->pos++;
          |      return obj;
          |    }
          |    if (p->input[p->pos] != ',') {
          |      fm_set_error(p->error, p->error_cap, "expected object comma");
          |      return NULL;
          |    }
          |    p->pos++;
          |  }
          |  fm_set_error(p->error, p->error_cap, "unterminated object");
          |  return NULL;
          |}
          |
          |static FmValue* fm_json_parse_number(FmJsonParser* p) {
          |  char* end = NULL;
          |  double number = strtod(p->input + p->pos, &end);
          |  if (end == p->input + p->pos) {
          |    fm_set_error(p->error, p->error_cap, "expected number");
          |    return NULL;
          |  }
          |  p->pos = (size_t)(end - p->input);
          |  return fm_value_number(p->arena, number);
          |}
          |
          |static FmValue* fm_json_parse_value_internal(FmJsonParser* p) {
          |  fm_json_skip_ws(p);
          |  char ch = p->input[p->pos];
          |  if (ch == '"') {
          |    char* text = fm_json_parse_string_raw(p);
          |    return text ? fm_value_string_borrowed(p->arena, text) : NULL;
          |  }
          |  if (ch == '{') return fm_json_parse_object(p);
          |  if (ch == '[') return fm_json_parse_array(p);
          |  if (ch == '-' || (ch >= '0' && ch <= '9')) return fm_json_parse_number(p);
          |  if (fm_json_match(p, "true")) return fm_value_bool(p->arena, true);
          |  if (fm_json_match(p, "false")) return fm_value_bool(p->arena, false);
          |  if (fm_json_match(p, "null")) return fm_value_null(p->arena);
          |  fm_set_error(p->error, p->error_cap, "unexpected JSON token");
          |  return NULL;
          |}
          |
          |static FmValue* fm_json_parse(FmArena* arena, const char* input, char* error, size_t error_cap) {
          |  if (!input) {
          |    fm_set_error(error, error_cap, "JSON input is null");
          |    return NULL;
          |  }
          |  FmJsonParser parser = { .input = input, .pos = 0, .arena = arena, .error = error, .error_cap = error_cap };
          |  FmValue* value = fm_json_parse_value_internal(&parser);
          |  if (!value) return NULL;
          |  fm_json_skip_ws(&parser);
          |  if (parser.input[parser.pos] != '\0') {
          |    fm_set_error(error, error_cap, "trailing JSON content");
          |    return NULL;
          |  }
          |  return value;
          |}
          |""".stripMargin

    s"""|${JsonSerialization.renderJsonBaseSupport}
        |
        |typedef struct FmArenaChunk {
        |  struct FmArenaChunk* next;
        |  size_t used;
        |  size_t cap;
        |  unsigned char data[];
        |} FmArenaChunk;
        |
        |typedef struct {
        |  FmArenaChunk* chunks;
        |} FmArena;
        |
        |typedef enum {
        |  FM_VALUE_NULL,
        |  FM_VALUE_BOOL,
        |  FM_VALUE_NUMBER,
        |  FM_VALUE_STRING,
        |  FM_VALUE_ARRAY,
        |  FM_VALUE_OBJECT
        |} FmValueKind;
        |
        |typedef struct FmValue FmValue;
        |
        |typedef struct FmObjectField {
        |  const char* key;
        |  FmValue* value;
        |  struct FmObjectField* next;
        |} FmObjectField;
        |
        |typedef struct {
        |  size_t len;
        |  size_t cap;
        |  FmValue** items;
        |} FmArray;
        |
        |typedef struct {
        |  FmObjectField* first;
        |  FmObjectField* last;
        |} FmObject;
        |
        |struct FmValue {
        |  FmValueKind kind;
        |  union {
        |    bool boolean;
        |    double number;
        |    const char* string;
        |    FmArray array;
        |    FmObject object;
        |  } as;
        |};
        |
        |static void fm_arena_init(FmArena* arena) {
        |  arena->chunks = NULL;
        |}
        |
        |static void fm_arena_free(FmArena* arena) {
        |  FmArenaChunk* chunk = arena->chunks;
        |  while (chunk) {
        |    FmArenaChunk* next = chunk->next;
        |    free(chunk);
        |    chunk = next;
        |  }
        |  arena->chunks = NULL;
        |}
        |
        |static void* fm_arena_alloc(FmArena* arena, size_t size) {
        |  size_t aligned = (size + 7u) & ~((size_t)7u);
        |  FmArenaChunk* chunk = arena->chunks;
        |  if (!chunk || chunk->used + aligned > chunk->cap) {
        |    size_t cap = aligned > 4096u ? aligned : 4096u;
        |    chunk = (FmArenaChunk*)malloc(sizeof(FmArenaChunk) + cap);
        |    if (!chunk) abort();
        |    chunk->next = arena->chunks;
        |    chunk->used = 0;
        |    chunk->cap = cap;
        |    arena->chunks = chunk;
        |  }
        |  void* ptr = chunk->data + chunk->used;
        |  chunk->used += aligned;
        |  memset(ptr, 0, size);
        |  return ptr;
        |}
        |
        |static char* fm_arena_strdup(FmArena* arena, const char* text) {
        |  size_t len = text ? strlen(text) : 0;
        |  char* copy = (char*)fm_arena_alloc(arena, len + 1);
        |  if (len > 0) memcpy(copy, text, len);
        |  copy[len] = '\\0';
        |  return copy;
        |}
        |
        |static char* __fm_json_strdup(const char* text) {
        |  size_t len = text ? strlen(text) : 0;
        |  char* copy = (char*)malloc(len + 1);
        |  if (!copy) return NULL;
        |  if (len > 0) memcpy(copy, text, len);
        |  copy[len] = '\\0';
        |  return copy;
        |}
        |
        |static bool fm_set_error(char* error, size_t cap, const char* message) {
        |  if (error && cap > 0) {
        |    snprintf(error, cap, "%s", message ? message : "JSON error");
        |  }
        |  return false;
        |}
        |
        |static FmValue* fm_value_new(FmArena* arena, FmValueKind kind) {
        |  FmValue* value = (FmValue*)fm_arena_alloc(arena, sizeof(FmValue));
        |  value->kind = kind;
        |  return value;
        |}
        |
        |static FmValue* fm_value_null(FmArena* arena) {
        |  return fm_value_new(arena, FM_VALUE_NULL);
        |}
        |
        |static FmValue* fm_value_bool(FmArena* arena, bool boolean) {
        |  FmValue* value = fm_value_new(arena, FM_VALUE_BOOL);
        |  value->as.boolean = boolean;
        |  return value;
        |}
        |
        |static FmValue* fm_value_number(FmArena* arena, double number) {
        |  FmValue* value = fm_value_new(arena, FM_VALUE_NUMBER);
        |  value->as.number = number;
        |  return value;
        |}
        |
        |static FmValue* fm_value_string_borrowed(FmArena* arena, const char* text) {
        |  FmValue* value = fm_value_new(arena, FM_VALUE_STRING);
        |  value->as.string = text ? text : "";
        |  return value;
        |}
        |
        |static FmValue* fm_value_string(FmArena* arena, const char* text) {
        |  return fm_value_string_borrowed(arena, fm_arena_strdup(arena, text ? text : ""));
        |}
        |
        |static FmValue* fm_value_array(FmArena* arena) {
        |  FmValue* value = fm_value_new(arena, FM_VALUE_ARRAY);
        |  value->as.array.len = 0;
        |  value->as.array.cap = 0;
        |  value->as.array.items = NULL;
        |  return value;
        |}
        |
        |static FmValue* fm_value_object(FmArena* arena) {
        |  FmValue* value = fm_value_new(arena, FM_VALUE_OBJECT);
        |  value->as.object.first = NULL;
        |  value->as.object.last = NULL;
        |  return value;
        |}
        |
        |static void fm_array_add(FmArena* arena, FmValue* array, FmValue* item) {
        |  if (array->as.array.len == array->as.array.cap) {
        |    size_t next_cap = array->as.array.cap == 0 ? 4 : array->as.array.cap * 2;
        |    FmValue** next = (FmValue**)fm_arena_alloc(arena, sizeof(FmValue*) * next_cap);
        |    if (array->as.array.items && array->as.array.len > 0) {
        |      memcpy(next, array->as.array.items, sizeof(FmValue*) * array->as.array.len);
        |    }
        |    array->as.array.items = next;
        |    array->as.array.cap = next_cap;
        |  }
        |  array->as.array.items[array->as.array.len++] = item;
        |}
        |
        |static void fm_object_add(FmArena* arena, FmValue* object, const char* key, FmValue* item) {
        |  FmObjectField* field = (FmObjectField*)fm_arena_alloc(arena, sizeof(FmObjectField));
        |  field->key = fm_arena_strdup(arena, key);
        |  field->value = item;
        |  field->next = NULL;
        |  if (object->as.object.last) object->as.object.last->next = field;
        |  else object->as.object.first = field;
        |  object->as.object.last = field;
        |}
        |
        |static FmValue* fm_object_get(FmValue* object, const char* key) {
        |  if (!object || object->kind != FM_VALUE_OBJECT) return NULL;
        |  for (FmObjectField* field = object->as.object.first; field; field = field->next) {
        |    if (strcmp(field->key, key) == 0) return field->value;
        |  }
        |  return NULL;
        |}
        |
        |static void fm_json_append_value(__fm_string_builder* sb, FmValue* value);
        |
        |static void fm_json_append_value(__fm_string_builder* sb, FmValue* value) {
        |  if (!value) {
        |    __fm_sb_append(sb, "null");
        |    return;
        |  }
        |  switch (value->kind) {
        |    case FM_VALUE_NULL:
        |      __fm_sb_append(sb, "null");
        |      break;
        |    case FM_VALUE_BOOL:
        |      __fm_sb_append(sb, value->as.boolean ? "true" : "false");
        |      break;
        |    case FM_VALUE_NUMBER: {
        |      char tmp[64];
        |      snprintf(tmp, sizeof(tmp), "%.17g", value->as.number);
        |      __fm_sb_append(sb, tmp);
        |      break;
        |    }
        |    case FM_VALUE_STRING:
        |      __fm_json_append_escaped_string(sb, value->as.string);
        |      break;
        |    case FM_VALUE_ARRAY:
        |      __fm_sb_append_char(sb, '[');
        |      for (size_t i = 0; i < value->as.array.len; ++i) {
        |        if (i > 0) __fm_sb_append_char(sb, ',');
        |        fm_json_append_value(sb, value->as.array.items[i]);
        |      }
        |      __fm_sb_append_char(sb, ']');
        |      break;
        |    case FM_VALUE_OBJECT: {
        |      __fm_sb_append_char(sb, '{');
        |      bool first = true;
        |      for (FmObjectField* field = value->as.object.first; field; field = field->next) {
        |        if (!first) __fm_sb_append_char(sb, ',');
        |        first = false;
        |        __fm_json_append_escaped_string(sb, field->key);
        |        __fm_sb_append_char(sb, ':');
        |        fm_json_append_value(sb, field->value);
        |      }
        |      __fm_sb_append_char(sb, '}');
        |      break;
        |    }
        |  }
        |}
        |
        |static const char* fm_json_stringify(FmValue* value) {
        |  __fm_string_builder sb;
        |  __fm_sb_init(&sb);
        |  fm_json_append_value(&sb, value);
        |  return __fm_sb_finish(&sb);
        |}
        |$parser""".stripMargin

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
        case 0x08                        => "\\b"
        case 0x09                        => "\\t"
        case 0x0a                        => "\\n"
        case 0x0c                        => "\\f"
        case 0x0d                        => "\\r"
        case 0x22                        => "\\\""
        case 0x5c                        => "\\\\"
        case b if b >= 0x20 && b <= 0x7e => b.toChar.toString
        case b                           => f"\\x$b%02x"
      }
      .mkString
