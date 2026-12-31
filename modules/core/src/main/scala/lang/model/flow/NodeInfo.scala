package lang.model.flow

import lang.SourceRef
import lang.model.FormosaType

/** What the compiler knows about a flow expression or statement besides its meaning.
  *
  * Nodes take it as a `using` parameter, which Scala leaves out of equality, patterns and `productIterator`. Positions
  * and types can therefore never change a fingerprint. A pass that rebuilds a node must bring the
  * details of the original into scope with `given NodeInfo = node.info`, or the new node has none.
  *
  * @param tpe
  *   type found by the type checker.
  * @param keyword
  *   `and`, `or` or `not` for a conditional that the parser made from this operator
  * @param types
  *   type of each parameter in a call to a generic flow, found by the type checker
  */
final case class NodeInfo(
    source: Option[SourceRef] = None,
    tpe: Option[FormosaType] = None,
    keyword: Option[String] = None,
    types: List[FormosaType] = Nil
)

object NodeInfo:
  given empty: NodeInfo = NodeInfo()
