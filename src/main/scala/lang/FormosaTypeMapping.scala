package lang

trait FormosaTypeMapping:
  def mapType(formosaType: String): String
  def getFormat(tpe: String): String
  def parseArgument(tpe: String, idx: Int): String

object FormosaToCTypeMapping extends FormosaTypeMapping:
  private val mapping = Map(
    "int"    -> "int32_t",
    "long"   -> "int64_t",
    "float"  -> "float",
    "double" -> "double",
    "string" -> "const char*",
    "bool"   -> "bool",
    "unit"   -> "void"
  )

  override def mapType(formosaType: String): String =
    mapping.getOrElse(formosaType, throw new IllegalArgumentException(s"Unsupported type: $formosaType"))

  def mapType(formosaType: String, knownStructs: Set[String]): String =
    mapping.getOrElse(
      formosaType,
      if knownStructs.contains(formosaType) then formosaType
      else throw new IllegalArgumentException(s"Unsupported type: $formosaType")
    )

  override def getFormat(tpe: String): String = tpe match
    case "int"    => "%d"
    case "long"   => "%ld"
    case "float"  => "%f"
    case "double" => "%lf"
    case "string" => "%s"
    case "bool"   => "%d"
    case "unit"   => ""
    case _        => "%s"

  override def parseArgument(tpe: String, idx: Int): String = tpe match
    case "int"    => s"(int32_t)atoi(argv[$idx])"
    case "long"   => s"(int64_t)atoll(argv[$idx])"
    case "float"  => s"(float)atof(argv[$idx])"
    case "double" => s"(double)atof(argv[$idx])"
    case "string" => s"argv[$idx]"
    case "bool"   => s"(bool)atoi(argv[$idx])"
    case "unit"   => throw new IllegalArgumentException("'unit' is not a valid input type")
    case other    => throw new IllegalArgumentException(s"Unsupported type: $other")
