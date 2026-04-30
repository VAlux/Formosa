package lang.model

enum BlockState derives CanEqual:
  case Fluid
  case Crystallized

final case class Block(
    definition: BlockDef,
    goSource: String
)
