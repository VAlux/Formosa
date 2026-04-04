package prompt

import lang.{BlockDef, StructDef}

trait FormosaPrompt:
  def renderSystem: String
  def renderUser(blockDef: BlockDef, structs: List[StructDef] = Nil): String

  def cType(t: String, structs: Set[String] = Set.empty): String = t match
    case "int"    => "int32_t"
    case "long"   => "int64_t"
    case "float"  => "float"
    case "double" => "double"
    case "string" => "const char*"
    case "bool"   => "bool"
    case "unit"   => "void"
    case other if structs.contains(other) => other
    case other => throw new IllegalArgumentException(s"Unsupported type: $other")
