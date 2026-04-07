package prompt

import lang.{BlockDef, StructDef}

trait FormosaPrompt:
  def renderSystem: String
  def renderUser(blockDef: BlockDef, structs: List[StructDef] = Nil): String
