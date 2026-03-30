package prompt

import lang.BlockDef

trait FormosaPrompt:
  def renderSystem: String
  def renderUser(blockDef: BlockDef): String

  def watScalar(t: String): String = t match
    case "i32" | "i64" | "f32" | "f64" => t
    case other => throw new IllegalArgumentException(s"Unsupported type in v1: $other")
