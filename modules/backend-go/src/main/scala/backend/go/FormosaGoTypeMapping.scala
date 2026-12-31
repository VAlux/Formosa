package backend.go

import lang.model.FormosaType
import lang.model.flow.Flow
import lang.model.flow.Flow.{StructDef}
import lang.model.flow.FlowLiteral
import lang.model.flow.FlowLiteral.*
import versioning.Fingerprint

/** Shared mapping utilities for translating Formosa types, names, and literals to Go representations. */
object FormosaGoTypeMapping:
  private val goKeywords = Set(
    "break",
    "default",
    "func",
    "interface",
    "select",
    "case",
    "defer",
    "go",
    "map",
    "struct",
    "chan",
    "else",
    "goto",
    "package",
    "switch",
    "const",
    "fallthrough",
    "if",
    "range",
    "type",
    "continue",
    "for",
    "import",
    "return",
    "var"
  )

  private val predeclared = Set(
    "any",
    "bool",
    "byte",
    "comparable",
    "complex64",
    "complex128",
    "error",
    "float32",
    "float64",
    "int",
    "int8",
    "int16",
    "int32",
    "int64",
    "rune",
    "string",
    "uint",
    "uint8",
    "uint16",
    "uint32",
    "uint64",
    "uintptr",
    "true",
    "false",
    "iota",
    "nil",
    "append",
    "cap",
    "clear",
    "close",
    "complex",
    "copy",
    "delete",
    "imag",
    "len",
    "make",
    "max",
    "min",
    "new",
    "panic",
    "print",
    "println",
    "real",
    "recover"
  )

  def enumName(domain: FormosaType.Finite): String = s"__fm_enum_${domain.id.length}_${sanitizeToken(domain.id)}"
  def variantName(domain: FormosaType.Finite, name: String): String = s"${enumName(domain)}_$name"

  def mapType(formosaType: FormosaType): String = formosaType match
    case FormosaType.Int32            => "int32"
    case FormosaType.Int64            => "int64"
    case FormosaType.Float32          => "float32"
    case FormosaType.Float64          => "float64"
    case FormosaType.String | FormosaType.Html => "string"
    case FormosaType.Bytes            => "[]byte"
    case FormosaType.Bool             => "bool"
    case FormosaType.Unit             => ""
    case d: FormosaType.Finite => enumName(d)
    case FormosaType.Named(name)      => sanitizeTypeName(name)
    case FormosaType.Array(elem, len) => s"[$len]${mapType(elem)}"
    case FormosaType.ListOf(elem)     => s"[]${mapType(elem)}"
    case _: (FormosaType.Applied | FormosaType.Param) => unspecialized(formosaType)

  def mapType(formosaType: FormosaType, knownStructs: Set[String]): String =
    mapType(formosaType)

  def sanitizeName(name: String): String =
    val sanitized = sanitizeToken(name)
    if goKeywords.contains(sanitized) || predeclared.contains(sanitized) || sanitized.startsWith("__fm_enum_") then
      s"formosa_$sanitized"
    else sanitized

  /** Name of the Go file for a callable. The name of a copy can be longer than the 255 characters of a file name. */
  def fileName(callable: String, suffix: String): String =
    val name = sanitizeName(callable)
    val short = if name.length <= 150 then name else s"${name.take(130)}_${Fingerprint.digest(callable).take(16)}"
    s"${short}_$suffix.go"

  def sanitizeTypeName(name: String): String =
    exportIdentifier(sanitizeName(name))

  def fieldName(name: String): String =
    exportIdentifier(sanitizeName(name))

  def jsonFieldTag(name: String): String =
    s"`json:${quoteGoString(name)}`"

  def sanitizeTypeToken(tpe: FormosaType): String = tpe match
    case FormosaType.Int32            => "int"
    case FormosaType.Int64            => "long"
    case FormosaType.Float32          => "float"
    case FormosaType.Float64          => "double"
    case FormosaType.String           => "string"
    case FormosaType.Bytes            => "bytes"
    case FormosaType.Bool             => "bool"
    case FormosaType.Unit             => "unit"
    case FormosaType.Html             => "html"
    case d: FormosaType.Finite => enumName(d)
    case FormosaType.Named(name)      => sanitizeName(name)
    case FormosaType.Array(elem, len) => s"a_${sanitizeTypeToken(elem)}_$len"
    case FormosaType.ListOf(elem)     => s"l_${sanitizeTypeToken(elem)}"
    case _: (FormosaType.Applied | FormosaType.Param) => unspecialized(tpe)

  private def unspecialized(tpe: FormosaType): Nothing =
    sys.error(s"Internal error in Go generation: '${tpe.render}' is not a concrete type")

  /** Normalize nested nil slices to empty lists for JSON without mutating the source. */
  def copyLists(src: String, tpe: FormosaType, structMap: Map[String, StructDef]): String =
    val goType = mapType(tpe)
    def nested(inner: FormosaType): Boolean = FormosaType.containsList(inner, structMap)
    tpe match
      case FormosaType.ListOf(elem) if nested(elem) =>
        s"func(v $goType) $goType { r := make($goType, len(v)); for i := range v { r[i] = ${copyLists("v[i]", elem, structMap)} }; return r }($src)"
      case FormosaType.ListOf(_) => s"append($goType{}, $src...)"
      case FormosaType.Array(elem, _) if nested(elem) =>
        s"func(v $goType) $goType { for i := range v { v[i] = ${copyLists("v[i]", elem, structMap)} }; return v }($src)"
      case FormosaType.Named(name) if nested(tpe) =>
        val fields = structMap(name).fields.filter(f => nested(f.tpe)).map { field =>
          val target = s"v.${fieldName(field.name)}"
          s"$target = ${copyLists(target, field.tpe, structMap)}"
        }
        s"func(v $goType) $goType { ${fields.mkString("; ")}; return v }($src)"
      case _ => src

  def literalType(value: FlowLiteral): FormosaType = value match
    case Int32(_)         => FormosaType.Int32
    case Int64(_)         => FormosaType.Int64
    case Float32(_)       => FormosaType.Float32
    case Float64(_)       => FormosaType.Float64
    case Str(_)           => FormosaType.String
    case Bool(_)          => FormosaType.Bool
    case Variant(domain, _) => domain
    case Pattern(name, _, _) => sys.error(s"Unresolved variant '$name'")
    case FlowLiteral.Unit => FormosaType.Unit

  def literalToGo(value: FlowLiteral): String = value match
    case Int32(v)         => v.toString
    case Int64(v)         => s"int64($v)"
    case Float32(v)       => s"float32($v)"
    case Float64(v)       => v.toString
    case Str(v)           => quoteGoString(v)
    case Bool(v)          => if v then "true" else "false"
    case Variant(domain, name) => variantName(domain, name)
    case Pattern(name, _, _) => sys.error(s"Unresolved variant '$name'")
    case FlowLiteral.Unit => "formosaUnit()"

  def jsonToGoLiteral(tpe: FormosaType, value: ujson.Value, structMap: Map[String, StructDef]): String = value match
    case ujson.Num(n) =>
      tpe match
        case FormosaType.Int32   => s"int32(${n.toLong})"
        case FormosaType.Int64   => s"int64(${n.toLong})"
        case FormosaType.Float32 => s"float32($n)"
        case FormosaType.Float64 => n.toString
        case other => throw new IllegalArgumentException(s"Received JSON number for non-numeric type '$other'")
    case ujson.Str(s) =>
      tpe match
        case FormosaType.String => quoteGoString(s)
        case FormosaType.Bytes  => s"[]byte(${quoteGoString(s)})"
        case other => throw new IllegalArgumentException(s"Received JSON string for non-string type '$other'")
    case ujson.True =>
      if tpe == FormosaType.Bool then "true"
      else throw new IllegalArgumentException(s"Received JSON boolean for non-bool type '$tpe'")
    case ujson.False =>
      if tpe == FormosaType.Bool then "false"
      else throw new IllegalArgumentException(s"Received JSON boolean for non-bool type '$tpe'")
    case ujson.Obj(fields) =>
      tpe match
        case FormosaType.Named(name) =>
          structMap.get(name) match
            case Some(structDef) =>
              val initializers = structDef.fields
                .map(field =>
                  s"${fieldName(field.name)}: ${jsonToGoLiteral(field.tpe, fields(field.name), structMap)}"
                )
                .mkString(", ")
              s"${sanitizeTypeName(name)}{$initializers}"
            case None =>
              throw new IllegalArgumentException(s"Received JSON object for non-struct type '$tpe'")
        case other =>
          throw new IllegalArgumentException(s"Received JSON object for non-struct type '$other'")
    case ujson.Arr(values) =>
      tpe match
        case FormosaType.Bytes =>
          val items = values.map {
            case ujson.Num(n) => s"byte(${n.toInt})"
            case other       => throw new IllegalArgumentException(s"Received non-number in bytes literal: $other")
          }.mkString(", ")
          s"[]byte{$items}"
        case arrayType: FormosaType.Array =>
          if values.size != arrayType.size then
            throw new IllegalArgumentException(
              s"Array example length mismatch for '${arrayType.render}': expected ${arrayType.size}, got ${values.size}"
            )
          val items = values.map(jsonToGoLiteral(arrayType.elementType, _, structMap)).mkString(", ")
          s"${mapType(arrayType)}{$items}"
        case list: FormosaType.ListOf =>
          s"${mapType(list)}{${values.map(jsonToGoLiteral(list.elementType, _, structMap)).mkString(", ")}}"
        case other =>
          throw new IllegalArgumentException(s"Received JSON array for non-array type '$other'")
    case other => throw new IllegalArgumentException(s"Unsupported example value: $other")

  /** Text of a scalar. Decimals never use an exponent and have the fewest digits that read back as the same value. */
  def textOf(value: String, tpe: FormosaType): String = tpe match
    case FormosaType.String  => value
    case FormosaType.Bool    => s"strconv.FormatBool($value)"
    case FormosaType.Int32   => s"strconv.FormatInt(int64($value), 10)"
    case FormosaType.Int64   => s"strconv.FormatInt($value, 10)"
    case FormosaType.Float32 => s"strconv.FormatFloat(float64($value), 'f', -1, 32)"
    case FormosaType.Float64 => s"strconv.FormatFloat($value, 'f', -1, 64)"
    case other               => sys.error(s"Internal error in Go generation: '${other.render}' has no text form")

  def parseArgument(tpe: FormosaType, idx: Int): String = tpe match
    case FormosaType.Int32   => s"formosaParseInt32Arg($idx)"
    case FormosaType.Int64   => s"formosaParseInt64Arg($idx)"
    case FormosaType.Float32 => s"formosaParseFloat32Arg($idx)"
    case FormosaType.Float64 => s"formosaParseFloat64Arg($idx)"
    case FormosaType.String  => s"os.Args[$idx]"
    case FormosaType.Bool    => s"formosaParseBoolArg($idx)"
    case FormosaType.Unit    => throw new IllegalArgumentException("'unit' is not a valid input type")
    case other => throw new IllegalArgumentException(s"CLI input parsing is not supported for type: ${other.render}")

  def quoteGoString(value: String): String =
    val escaped = value.flatMap {
      case '\\' => "\\\\"
      case '"'  => "\\\""
      case '\n' => "\\n"
      case '\r' => "\\r"
      case '\t' => "\\t"
      case '\b' => "\\b"
      case '\f' => "\\f"
      // Go accepts a byte order mark only at the start of a file.
      case '\uFEFF' => "\\ufeff"
      case c if c < ' ' => f"\\x${c.toInt}%02x"
      case c => c.toString
    }
    s""""$escaped""""

  private def sanitizeToken(name: String): String =
    // A concrete copy such as `Pair<int, string>` becomes `Pair_int_string`, and `count<int>#1` becomes `count_int__f1`.
    val base =
      if Flow.isCopy(name) then Flow.joinedName(name) else name.replaceAll("[^a-zA-Z0-9_]", "_")
    val nonEmpty = if base.isEmpty then "formosa" else base
    if nonEmpty.headOption.exists(_.isDigit) then s"formosa_$nonEmpty" else nonEmpty

  private def exportIdentifier(name: String): String =
    if name.isEmpty then "Formosa"
    else name.head.toUpper.toString + name.tail
