package lang.model

/** Deterministic compiler-generated callable exposed to Formosa flows.
  *
  * Generated callables are pure compiler output. They are linked directly, not crystallized blocks, so they never
  * participate in the LLM/cache pipeline.
  */
sealed trait GeneratedCallableDef derives CanEqual:
  def name: String
  def path: String
  def content: String
  def inputs: List[Port]
  def output: Port

object GeneratedCallableDef:
  final case class Asset(
      name: String,
      path: String,
      content: String,
      inputs: List[Port] = Nil,
      templated: Boolean = false
  ) extends GeneratedCallableDef:
    override val output: Port = Port("body", FormosaType.String)

  final case class DerivedEncoder(
      name: String,
      targetType: String,
      format: DeriveFormat
  ) extends GeneratedCallableDef:
    override val path: String = s"$targetType @derives ${format.token}"
    override val content: String = ""
    override val inputs: List[Port] = List(Port("value", FormosaType.Named(targetType)))
    override val output: Port = Port(format.token, FormosaType.String)

  final case class DerivedDecoder(
      name: String,
      targetType: String,
      resultType: String,
      format: DeriveFormat
  ) extends GeneratedCallableDef:
    override val path: String = s"$targetType @derives ${format.token}"
    override val content: String = ""
    override val inputs: List[Port] = List(Port(format.token, FormosaType.String))
    override val output: Port = Port("result", FormosaType.Named(resultType))
