package lang.parser

private[parser] final case class FlowSyntaxError(line: Int, detail: String) extends RuntimeException(detail)

private[parser] object FlowSyntaxError:
  def offset[A](lines: Int)(parse: => A): A =
    try parse
    catch
      case error: FlowSyntaxError => throw error.copy(line = error.line + lines)
      case error: RuntimeException => throw FlowSyntaxError(lines + 1, error.getMessage)

private[parser] final case class FlowLine(number: Int, text: String):
  val indent: Int = ParserKit.indentWidth(text)
  val content: String = text.trim
