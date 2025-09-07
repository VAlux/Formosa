package lang

import shared.{Show, ShowMarkdown}
import ujson.{Arr, Value}

enum BlockState derives CanEqual:
  case Fluid
  case Crystallized

final case class Port(name: String, tpe: String)

final case class Example(args: Arr, value: Value)

object Example:
  given ShowMarkdown[Example]:
    extension (example: Example) override def show(): String =
      s"**Example:** [${example.args.value.mkString(", ")}] => ${example.value.render()}"

final case class BlockDef(
    name: String,
    inputs: List[Port],
    output: Port,
    description: String,
    examples: List[Example],
    state: BlockState = BlockState.Fluid)

object BlockDef:
  given Show[BlockDef]:
    extension (block: BlockDef) override def show(): String =
      s"""BlockDef(name=${block.name}, 
         |inputs=${block.inputs},
         |output=${block.output},
         |description=${block.description},
         |examples=${block.examples},
         |state=${block.state})""".stripMargin

  given ShowMarkdown[BlockDef]:
    extension (block: BlockDef) override def show(): String =
      s"""### Block: ${block.name}
         |**Inputs:** ${block.inputs}
         |**Output:** ${block.output}
         |**Description:** ${block.description}
         |${block.examples.map(_.show()).mkString("\n")}
         |""".stripMargin
         
final case class Block(definition: BlockDef, wat: String, wasmBytes: Array[Byte])

object Block:
  given ShowMarkdown[Block]:
    extension (block: Block) override def show(): String = block.definition.show()

final case class ProgramDef(blocks: List[BlockDef])

final case class Program(blocks: List[Block]):
  def coherent: Boolean = blocks.forall(_.definition.state == BlockState.Crystallized)