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
      content: String
  ) extends GeneratedCallableDef:
    override val inputs: List[Port] = Nil
    override val output: Port = Port("body", FormosaType.String)

  final case class Template(
      name: String,
      path: String,
      inputs: List[Port],
      content: String
  ) extends GeneratedCallableDef:
    override val output: Port = Port("body", FormosaType.String)

  final case class JsonEncoder(
      name: String,
      targetType: String
  ) extends GeneratedCallableDef:
    override val path: String = s"$targetType @derives json"
    override val content: String = ""
    override val inputs: List[Port] = List(Port("value", FormosaType.Named(targetType)))
    override val output: Port = Port("json", FormosaType.String)

  final case class JsonDecoder(
      name: String,
      targetType: String,
      resultType: String
  ) extends GeneratedCallableDef:
    override val path: String = s"$targetType @derives json"
    override val content: String = ""
    override val inputs: List[Port] = List(Port("json", FormosaType.String))
    override val output: Port = Port("result", FormosaType.Named(resultType))
