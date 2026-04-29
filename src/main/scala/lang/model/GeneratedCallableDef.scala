package lang.model

/** Deterministic compiler-generated callable exposed to Formosa flows.
  *
  * Generated callables are pure string-producing functions backed by source assets or templates. They are linked as
  * checked-in compiler output, not crystallized blocks, so they never participate in the LLM/cache pipeline.
  */
sealed trait GeneratedCallableDef derives CanEqual:
  def name: String
  def path: String
  def content: String
  def inputs: List[Port]
  def output: Port = Port("body", FormosaType.String)

object GeneratedCallableDef:
  final case class Asset(
      name: String,
      path: String,
      content: String
  ) extends GeneratedCallableDef:
    override val inputs: List[Port] = Nil

  final case class Template(
      name: String,
      path: String,
      inputs: List[Port],
      content: String
  ) extends GeneratedCallableDef
