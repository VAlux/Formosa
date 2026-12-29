package lang.model

/** MIME type of a static asset. */
sealed abstract class AssetContentType(val mime: String) derives CanEqual

object AssetContentType:
  case object Html extends AssetContentType("text/html")
  case object Css extends AssetContentType("text/css")
  case object JavaScript extends AssetContentType("text/javascript")

  val all: List[AssetContentType] = List(Html, Css, JavaScript)
  val supportedMimes: List[String] = all.map(_.mime)

  private val byMime: Map[String, AssetContentType] = all.map(ct => ct.mime -> ct).toMap

  def fromMime(mime: String): Option[AssetContentType] = byMime.get(mime.trim.toLowerCase)

