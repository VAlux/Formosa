package prompt

import lang.model.BlockDef
import lang.model.flow.Flow.StructDef

trait FormosaPrompt:
  def renderSystem: String
  def renderUser(blockDef: BlockDef, structs: List[StructDef] = Nil): String
