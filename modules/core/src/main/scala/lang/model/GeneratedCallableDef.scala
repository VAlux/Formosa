package lang.model

import lang.source.SourceTemplateEngine

/** Deterministic compiler-generated callable exposed to Formosa flows.
  */
sealed trait GeneratedCallableDef derives CanEqual:
  def name: String
  def path: String
  def content: String
  def inputs: List[Port]
  def output: Port

object GeneratedCallableDef:
  /** @param references
    *   complete content of the static assets that the template includes
    */
  final case class Asset(
      name: String,
      path: String,
      content: String,
      inputs: List[Port] = Nil,
      templated: Boolean = false,
      references: Map[String, String] = Map.empty
  ) extends GeneratedCallableDef:
    /** A template escapes its values, so its result is safe markup. Style and script files stay text. */
    override val output: Port =
      Port("body", if templated && SourceTemplateEngine.isHtml(path) then FormosaType.Html else FormosaType.String)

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
