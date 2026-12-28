package lang.model.flow

import lang.SourceRef
import lang.model.FormosaType

/** What the compiler knows about a flow expression or statement besides its meaning.
  *
  * Nodes take it as a `using` parameter, which Scala leaves out of equality, patterns and `productIterator`. Positions
  * and types can therefore never change a fingerprint or a block digest. A pass that rebuilds a node must bring the
  * details of the original into scope with `given NodeInfo = node.info`, or the new node has none.
  *
  * @param tpe
  *   type found by the type checker. A number literal keeps its written form in block tests, so its type can be wider
  *   than the literal
  * @param keyword
  *   `and`, `or` or `not` for a conditional that the parser made from this operator
  */
final case class NodeInfo(
    source: Option[SourceRef] = None,
    tpe: Option[FormosaType] = None,
    keyword: Option[String] = None
)

object NodeInfo:
  given empty: NodeInfo = NodeInfo()
