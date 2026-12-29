package lang.model

/** MIME type and file extension for static assets. */
sealed abstract class AssetContentType(val mime: String, val extension: String) derives CanEqual

object AssetContentType:
  case object Html extends AssetContentType("text/html", "html")
  case object Css extends AssetContentType("text/css", "css")
  case object JavaScript extends AssetContentType("text/javascript", "js")

  val all: List[AssetContentType] = List(Html, Css, JavaScript)
  val supportedMimes: List[String] = all.map(_.mime)

  private val byMime: Map[String, AssetContentType] = all.map(ct => ct.mime -> ct).toMap

  def fromMime(mime: String): Option[AssetContentType] = byMime.get(mime.trim.toLowerCase)

