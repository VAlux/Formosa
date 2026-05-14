package lang.model

case class BlockHeading(name: String, inputs: List[Port], output: Port)

case class EffectHeading(name: String, inputs: List[Port])

case class AssetHeading(name: String, inputs: List[Port], output: Port)