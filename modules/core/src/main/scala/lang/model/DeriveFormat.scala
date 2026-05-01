package lang.model

/** Registered source-level formats supported by `@derives`.
  *
  * The parser accepts arbitrary format tokens so it can produce semantic diagnostics, but only registered formats may
  * generate callables.
  */
final case class DeriveFormat(
    token: String,
    resultSuffix: String
) derives CanEqual:
  def resultTypeName(targetType: String): String = s"$targetType${resultSuffix}Result"

object DeriveFormat:
  val Json: DeriveFormat = DeriveFormat("json", "Json")

  val supported: List[DeriveFormat] = List(Json)

  def byToken(token: String): Option[DeriveFormat] =
    supported.find(_.token == token)

  def supportedTokens: String =
    supported.map(_.token).mkString(", ")
