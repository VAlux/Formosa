package prompt

import lang.BlockDef

trait FormosaPrompt:
  def renderSystem: String
  def renderUser(blockDef: BlockDef): String

  def cType(t: String): String = t match
    case "int"    => "int32_t"
    case "long"   => "int64_t"
    case "float"  => "float"
    case "double" => "double"
    case "string" => "const char*"
    case other => throw new IllegalArgumentException(s"Unsupported type: $other")
