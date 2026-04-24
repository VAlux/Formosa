package lang

import lang.model.flow.FlowLiteral.*
import lang.model.FormosaType
import lang.model.flow.Flow.StructDef
import lang.model.flow.FlowLiteral

/** Shared mapping utilities for translating Formosa types and literals to C-facing representations. */
object FormosaTypeMapping:
  /** Maps a semantic Formosa type to its emitted C type name.
    *
    * Arrays map to generated wrapper typedefs instead of raw `T[N]` so the resulting values can be assigned, returned,
    * and passed through expressions as first-class C values.
    */
  def mapType(formosaType: FormosaType): String = formosaType match
    case FormosaType.Int32            => "int32_t"
    case FormosaType.Int64            => "int64_t"
    case FormosaType.Float32          => "float"
    case FormosaType.Float64          => "double"
    case FormosaType.String           => "const char*"
    case FormosaType.Bytes            => "formosa_bytes"
    case FormosaType.Bool             => "bool"
    case FormosaType.Unit             => "void"
    case FormosaType.Named(name)      => name
    case arrayType: FormosaType.Array => arrayTypeName(arrayType)

  /** Legacy overload retained for callers that still thread the known-struct set through this API. */
  def mapType(formosaType: FormosaType, knownStructs: Set[String]): String =
    mapType(formosaType)

  /** Returns the stable generated typedef name used for a fixed-size array wrapper in emitted C. */
  def arrayTypeName(arrayType: FormosaType.Array): String =
    s"__fm_arr_${sanitizeTypeToken(arrayType.elementType)}_${arrayType.size}"

  /** Produces a typedef-safe token for nested generated type names. */
  def sanitizeTypeToken(tpe: FormosaType): String = tpe match
    case FormosaType.Int32            => "int"
    case FormosaType.Int64            => "long"
    case FormosaType.Float32          => "float"
    case FormosaType.Float64          => "double"
    case FormosaType.String           => "string"
    case FormosaType.Bytes            => "bytes"
    case FormosaType.Bool             => "bool"
    case FormosaType.Unit             => "unit"
    case FormosaType.Named(name)      => name.replaceAll("[^a-zA-Z0-9_]", "_")
    case arrayType: FormosaType.Array => s"a_${sanitizeTypeToken(arrayType.elementType)}_${arrayType.size}"

  /** Returns the Formosa type represented by a flow literal. */
  def literalType(value: FlowLiteral): FormosaType = value match
    case Int32(_)         => FormosaType.Int32
    case Int64(_)         => FormosaType.Int64
    case Float32(_)       => FormosaType.Float32
    case Float64(_)       => FormosaType.Float64
    case Str(_)           => FormosaType.String
    case Bool(_)          => FormosaType.Bool
    case FlowLiteral.Unit => FormosaType.Unit

  /** Renders a Formosa literal as a C expression. */
  def literalToC(value: FlowLiteral): String = value match
    case Int32(v)         => v.toString
    case Int64(v)         => v.toString
    case Float32(v)       => s"${v}f"
    case Float64(v)       => v.toString
    case Str(v)           => s""""${escapeCString(v)}""""
    case Bool(v)          => if v then "true" else "false"
    case FlowLiteral.Unit => "/* unit */"

  /** Escapes a string for direct use in a generated C string literal. */
  def escapeCString(value: String): String =
    value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t")

  /** Renders a parsed JSON example value as a C literal for block validation harnesses.
    *
    * Arrays are materialized as wrapper-typedef compound literals so validation uses the same by-value representation
    * as the linker and structured flow code generator.
    */
  def jsonToCLiteral(tpe: FormosaType, value: ujson.Value, structMap: Map[String, StructDef]): String = value match
    case ujson.Num(n) =>
      tpe match
        case FormosaType.Int32 | FormosaType.Int64 => n.toLong.toString
        case FormosaType.Float32                   => s"${n}f"
        case FormosaType.Float64                   => n.toString
        case other => throw new IllegalArgumentException(s"Received JSON number for non-numeric type '$other'")
    case ujson.Str(s) =>
      tpe match
        case FormosaType.String => s""""${escapeCString(s)}""""
        case other => throw new IllegalArgumentException(s"Received JSON string for non-string type '$other'")
    case ujson.True =>
      if tpe == FormosaType.Bool then "1"
      else throw new IllegalArgumentException(s"Received JSON boolean for non-bool type '$tpe'")
    case ujson.False =>
      if tpe == FormosaType.Bool then "0"
      else throw new IllegalArgumentException(s"Received JSON boolean for non-bool type '$tpe'")
    case ujson.Obj(fields) =>
      tpe match
        case FormosaType.Named(name) =>
          structMap.get(name) match
            case Some(structDef) =>
              val initializers = structDef.fields
                .map(field => s".${field.name} = ${jsonToCLiteral(field.tpe, fields(field.name), structMap)}")
                .mkString(", ")
              s"($name){$initializers}"
            case None =>
              throw new IllegalArgumentException(s"Received JSON object for non-struct type '$tpe'")
        case other =>
          throw new IllegalArgumentException(s"Received JSON object for non-struct type '$other'")
    case ujson.Arr(values) =>
      tpe match
        case arrayType: FormosaType.Array =>
          if values.size != arrayType.size then
            throw new IllegalArgumentException(
              s"Array example length mismatch for '${arrayType.render}': expected ${arrayType.size}, got ${values.size}"
            )
          val items = values.map(jsonToCLiteral(arrayType.elementType, _, structMap)).mkString(", ")
          s"(${arrayTypeName(arrayType)}){ .data = { $items } }"
        case other =>
          throw new IllegalArgumentException(s"Received JSON array for non-array type '$other'")
    case other => throw new IllegalArgumentException(s"Unsupported example value: $other")

  /** Returns a `printf` format string for a Formosa scalar type.
    *
    * Composite values are rendered recursively elsewhere and therefore fall back to `%s` here.
    */
  def getFormat(tpe: FormosaType): String = tpe match
    case FormosaType.Int32   => "%d"
    case FormosaType.Int64   => "%ld"
    case FormosaType.Float32 => "%f"
    case FormosaType.Float64 => "%lf"
    case FormosaType.String  => "%s"
    case FormosaType.Bool    => "%d"
    case FormosaType.Bytes   => "%s"
    case FormosaType.Unit    => ""
    case _                   => "%s"

  /** Renders argv parsing code for a Formosa scalar input.
    *
    * Arrays and structs are intentionally unsupported on the CLI entrypoint today, matching linker validation for the
    * Main flow.
    */
  def parseArgument(tpe: FormosaType, idx: Int): String = tpe match
    case FormosaType.Int32   => s"(int32_t)atoi(argv[$idx])"
    case FormosaType.Int64   => s"(int64_t)atoll(argv[$idx])"
    case FormosaType.Float32 => s"(float)atof(argv[$idx])"
    case FormosaType.Float64 => s"(double)atof(argv[$idx])"
    case FormosaType.String  => s"argv[$idx]"
    case FormosaType.Bool    => s"(bool)atoi(argv[$idx])"
    case FormosaType.Unit    => throw new IllegalArgumentException("'unit' is not a valid input type")
    case other => throw new IllegalArgumentException(s"CLI input parsing is not supported for type: ${other.render}")
