package lang.parser

import lang.model.*

private[parser] object AssetParser:
  def content(
      name: String,
      inputs: List[Port],
      output: Port,
      mime: Option[String],
      directory: Option[String],
      body: List[String]
  ): StaticAssetContent =
    val label = "Static asset"
    if inputs.nonEmpty then sys.error(s"$label '$name' must declare an empty parameter list")
    if output.tpe != FormosaType.String then sys.error(s"$label '$name' must declare output type 'string'")
    val contentType = resolveContentType(name, mime, label)
    directory.foreach(validateAssetPath(name, _, label))
    val path = directory.getOrElse("")
    val content = body.reverse.dropWhile(_.isBlank).reverse
    if content.isEmpty then sys.error(s"$label '$name' needs literal content")
    StaticAssetContent(contentType, path, content.mkString("", "\n", "\n"))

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

  private def validateAssetPath(name: String, value: String, label: String): Unit =
    if value.startsWith("/") then sys.error(s"$label '$name' '@path' must be a relative directory, got '$value'")
    if value.split("[/\\\\]").contains("..") then
      sys.error(s"$label '$name' '@path' must not contain '..' segments, got '$value'")
