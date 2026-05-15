package lang.parser

/** A single line of a flow body annotated with its 1-based source number, raw text, computed indent and the trimmed
  * content (with leading list-bullet `-` removed). [[FlowBodyParser]] consumes a [[Vector]] of these and never
  * touches the raw string again.
  */
private[parser] final case class FlowLine(number: Int, text: String):
  private val stripped: String = text.dropWhile(c => c == ' ' || c == '\t')

  val indent: Int = ParserKit.indentWidth(text)

  val content: String =
    val withoutBullet =
      if stripped.startsWith("- ") then stripped.drop(2)
      else if stripped == "-" then ""
      else stripped
    withoutBullet.trim
