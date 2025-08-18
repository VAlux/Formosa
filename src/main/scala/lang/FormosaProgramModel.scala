package lang

import ujson.{Arr, Value}

enum BlockState derives CanEqual:
  case Fluid
  case Crystallized

final case class Port(name: String, tpe: String)

final case class Example(args: Arr, value: Value)

final case class BlockDef(
    name: String,
    inputs: List[Port],
    output: Port,
    description: String,
    examples: List[Example],
    state: BlockState = BlockState.Fluid,
    wat: Option[String] = None,
    wasmBytes: Option[Array[Byte]] = None
) {
  override def toString: String =
    s"BlockDef(name=$name, inputs=$inputs, output=$output, description=$description, examples=$examples, state=$state)"
}

final case class Program(blocks: List[BlockDef]):
  def coherent: Boolean = blocks.forall(_.state == BlockState.Crystallized)
