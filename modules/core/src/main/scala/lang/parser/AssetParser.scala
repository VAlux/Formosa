package lang.parser

import lang.model.*

private[parser] object AssetParser:
  def content(
      name: String,
      inputs: List[Port],
      output: Port,
      mime: Option[String],
      body: List[String]
  ): StaticAssetContent =
    val label = "Static asset"
    if inputs.nonEmpty then sys.error(s"$label '$name' must declare an empty parameter list")
    val contentType = resolveContentType(name, mime, label)
    val html = contentType == AssetContentType.Html
    if output.tpe != FormosaType.String && !(html && output.tpe == FormosaType.Html) then
      sys.error(s"$label '$name' must declare output type 'string'${if html then " or 'html'" else ""}")
    val content = body.reverse.dropWhile(_.isBlank).reverse
    if content.isEmpty then sys.error(s"$label '$name' needs literal content")
    StaticAssetContent(contentType, content.mkString("", "\n", "\n"))

  private def resolveContentType(name: String, mime: Option[String], label: String): AssetContentType =
    val raw = mime.getOrElse(sys.error(s"$label '$name' is missing required '@content-type' directive"))
    AssetContentType
      .fromMime(raw)
      .getOrElse(
        sys.error(
          s"$label '$name' declares unsupported content type '$raw'. " +
            s"Supported: ${AssetContentType.supportedMimes.mkString(", ")}"
        )
      )
