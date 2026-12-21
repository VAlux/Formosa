package lang.model

/** Supported content type for an LLM-generated asset block.
  *
  * Each entry knows its canonical MIME, the file extension used when writing the generated content alongside the
  * binary, and the name of the prompt resource that backends load to specialize LLM generation per content type. The
  * registry is intentionally closed; unsupported MIMEs are rejected at parse time.
  */
sealed abstract class AssetContentType(
    val mime: String,
    val extension: String,
    val promptResourceName: String
) derives CanEqual

object AssetContentType:
  case object Html extends AssetContentType("text/html", "html", "asset_html.md")
  case object Css extends AssetContentType("text/css", "css", "asset_css.md")
  case object JavaScript
      extends AssetContentType("text/javascript", "js", "asset_js.md")

  val all: List[AssetContentType] = List(Html, Css, JavaScript)
  val supportedMimes: List[String] = all.map(_.mime)

  private val byMime: Map[String, AssetContentType] = all.map(ct => ct.mime -> ct).toMap

  def fromMime(mime: String): Option[AssetContentType] = byMime.get(mime.trim.toLowerCase)

