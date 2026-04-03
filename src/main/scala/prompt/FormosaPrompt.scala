package prompt

import lang.BlockDef

trait FormosaPrompt:
  def renderSystem: String
  def renderUser(blockDef: BlockDef): String

  def cType(t: String): String = t match
    case "i32" | "int"    => "int32_t"
    case "i64" | "long"   => "int64_t"
    case "f32" | "float"  => "float"
    case "f64" | "double" => "double"
    case "string" | "str" => "const char*"
    case other => throw new IllegalArgumentException(s"Unsupported type: $other")
