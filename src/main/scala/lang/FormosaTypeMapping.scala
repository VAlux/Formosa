package lang

import lang.FlowLiteral.*

/** Shared mapping utilities for translating Formosa types and literals to C-facing representations. */
object FormosaTypeMapping:
  private val mapping = Map(
    "int" -> "int32_t",
    "long" -> "int64_t",
    "float" -> "float",
    "double" -> "double",
    "string" -> "const char*",
    "bool" -> "bool",
    "unit" -> "void"
  )

  /** Maps a scalar Formosa type to its C spelling. */
  def mapType(formosaType: String): String =
    mapping.getOrElse(formosaType, throw new IllegalArgumentException(s"Unsupported type: $formosaType"))

  /** Maps a Formosa type to C, allowing user-defined structs to pass through by name. */
  def mapType(formosaType: String, knownStructs: Set[String]): String =
    mapping.getOrElse(
      formosaType,
      if knownStructs.contains(formosaType) then formosaType
      else throw new IllegalArgumentException(s"Unsupported type: $formosaType")
    )

  /** Returns the Formosa type represented by a flow literal. */
  def literalType(value: FlowLiteral): String = value match
    case Int32(_)         => "int"
    case Int64(_)         => "long"
    case Float32(_)       => "float"
    case Float64(_)       => "double"
    case Str(_)           => "string"
    case Bool(_)          => "bool"
    case FlowLiteral.Unit => "unit"

  /** Escapes a string for direct use in a generated C string literal. */
  def escapeCString(value: String): String =
    value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t")

  /** Renders a Formosa literal as a C expression. */
  def literalToC(value: FlowLiteral): String = value match
    case Int32(v)         => v.toString
    case Int64(v)         => v.toString
    case Float32(v)       => s"${v}f"
    case Float64(v)       => v.toString
    case Str(v)           => s""""${escapeCString(v)}""""
    case Bool(v)          => if v then "true" else "false"
    case FlowLiteral.Unit => "/* unit */"

  /** Renders a parsed JSON example value as a C literal for block validation harnesses. */
  def jsonToCLiteral(tpe: String, value: ujson.Value, structMap: Map[String, StructDef]): String = value match
    case ujson.Num(n) =>
      tpe match
        case "int" | "long" => n.toLong.toString
        case "float"        => s"${n}f"
        case _              => n.toString
    case ujson.Str(s) => s""""${escapeCString(s)}""""
    case ujson.True   => "1"
    case ujson.False  => "0"
    case ujson.Obj(fields) =>
      structMap.get(tpe) match
        case Some(structDef) =>
          val initializers = structDef.fields
            .map(field => s".${field.name} = ${jsonToCLiteral(field.tpe, fields(field.name), structMap)}")
            .mkString(", ")
          s"($tpe){$initializers}"
        case None =>
          throw new IllegalArgumentException(s"Received JSON object for non-struct type '$tpe'")
    case other => throw new IllegalArgumentException(s"Unsupported example value: $other")

  /** Returns a `printf` format string for a Formosa scalar type. */
  def getFormat(tpe: String): String = tpe match
    case "int"    => "%d"
    case "long"   => "%ld"
    case "float"  => "%f"
    case "double" => "%lf"
    case "string" => "%s"
    case "bool"   => "%d"
    case "unit"   => ""
    case _        => "%s"

  /** Renders argv parsing code for a Formosa scalar input. */
  def parseArgument(tpe: String, idx: Int): String = tpe match
    case "int"    => s"(int32_t)atoi(argv[$idx])"
    case "long"   => s"(int64_t)atoll(argv[$idx])"
    case "float"  => s"(float)atof(argv[$idx])"
    case "double" => s"(double)atof(argv[$idx])"
    case "string" => s"argv[$idx]"
    case "bool"   => s"(bool)atoi(argv[$idx])"
    case "unit"   => throw new IllegalArgumentException("'unit' is not a valid input type")
    case other    => throw new IllegalArgumentException(s"Unsupported type: $other")
