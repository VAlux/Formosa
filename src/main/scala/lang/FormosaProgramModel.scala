package lang

import shared.{Show, ShowMarkdown}
import ujson.{Arr, Value}

enum BlockState derives CanEqual:
  case Fluid
  case Crystallized

final case class Port(name: String, tpe: String)

final case class Example(args: Arr, value: Value)

object Example:
  given ShowMarkdown[Example] with
    extension (example: Example)
      override def show(): String =
        s"- **Example:** [${example.args.value.mkString(", ")}] => ${example.value.render()}"

final case class BlockDef(
    name: String,
    inputs: List[Port],
    output: Port,
    description: String,
    examples: List[Example],
    state: BlockState = BlockState.Fluid
)

object BlockDef:
  given Show[BlockDef] with
    extension (block: BlockDef)
      override def show(): String =
        s"""BlockDef(
         |  name=${block.name}, 
         |  inputs=${block.inputs},
         |  output=${block.output},
         |  description=${block.description},
         |  examples=${block.examples},
         |  state=${block.state}
         |)""".stripMargin

  given ShowMarkdown[BlockDef] with
    extension (block: BlockDef)
      override def show(): String =
        s"""### Block: ${block.name}
         |- **Inputs:** ${block.inputs}
         |- **Output:** ${block.output}
         |- **Description:** ${block.description}
         |${block.examples.map(_.show()).mkString("\n")}
         |""".stripMargin

final case class Block(
    definition: BlockDef,
    wat: String,
    wasmBytes: Array[Byte]
)

object Block:
  given ShowMarkdown[Block] with
    extension (block: Block) override def show(): String = block.definition.show()

sealed trait Endpoint:
  val owner: String
  val port: String

object Endpoint:
  final case class In(port: String) extends Endpoint { override val owner = "IN" }
  final case class Out(port: String) extends Endpoint { override val owner = "OUT" }
  final case class Block(owner: String, port: String) extends Endpoint

final case class Wire(from: Endpoint, to: Endpoint)
final case class Flow(
    name: String,
    inputs: List[Port], // external flow inputs (IN.*)
    outputs: List[Port], // external flow outputs (OUT.*)
    wires: List[Wire]
)

object Flow:
  def getBlockNames(flow: Flow): Set[String] =
    flow.wires.flatMap {
      case Wire(Endpoint.Block(blockName, _), _) => Some(blockName)
      case Wire(_, Endpoint.Block(blockName, _)) => Some(blockName)
      case _                                     => None
    }.toSet

  given Show[Flow] with
    extension (flow: Flow)
      override def show(): String =
        s"""FlowDef(
           |  name=${flow.name}, 
           |  inputs=${flow.inputs}, 
           |  outputs=${flow.outputs}, 
           |  wires=
           |${flow.wires.map(w => s"\t\t${w.from.owner}.${w.from.port} -> ${w.to.owner}.${w.to.port}").mkString("\n")}
           |)""".stripMargin

  given ShowMarkdown[Flow] with
    extension (flow: Flow)
      override def show(): String =
        s"""## Flow: ${flow.name}
             |- **Inputs:** ${flow.inputs}
             |- **Outputs:** ${flow.outputs}
             |- **Wires:**
             |${flow.wires.map(w => s"  - ${w.from.owner}.${w.from.port} -> ${w.to.owner}.${w.to.port}").mkString("\n")}
             |""".stripMargin

final case class ProgramDef(blocks: List[BlockDef], flows: List[Flow] = Nil)

final case class Program(blocks: List[Block], flows: List[Flow] = Nil):
  def coherent: Boolean = blocks.forall(_.definition.state == BlockState.Crystallized)
