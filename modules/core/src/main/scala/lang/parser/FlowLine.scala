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

private[parser] object FlowLine:
  /** Fold lines inside open brackets before statement and expect parsing. Leave blank lines in their place so
    * diagnostics for later statements still refer to physical source lines.
    */
  def joinLiterals(lines: Vector[String]): Vector[String] =
    val result = lines.toArray
    var open = List.empty[(Char, Int)]
    var start = 0
    var previous = 0
    val joined = new StringBuilder
    for (line, index) <- lines.iterator.zipWithIndex if !line.isBlank do
      val indent = ParserKit.indentWidth(line)
      val content = line.trim
      if open.isEmpty then start = index
      else
        val (closing, base) = open.head
        val expected = if content.head == closing then base else base + 2
        if indent != expected then
          throw FlowSyntaxError(index + 1, "Expected two spaces per indentation level inside brackets")
        joined.append(ParserKit.lineBreak.toString * (index - previous)).append(content)
        result(index) = ""

      var quoted = false
      var escaped = false
      for ch <- content do
        if escaped then escaped = false
        else if quoted && ch == '\\' then escaped = true
        else if ch == '"' then quoted = !quoted
        else if !quoted then
          ch match
            case '{' => open = ('}', indent) :: open
            case '[' => open = (']', indent) :: open
            case '(' => open = (')', indent) :: open
            case '}' | ']' | ')' =>
              if !open.headOption.exists(_._1 == ch) then
                throw FlowSyntaxError(index + 1, s"Unexpected '$ch' in expression")
              open = open.tail
            case _ => ()
      previous = index
      if quoted then throw FlowSyntaxError(index + 1, "Unterminated string literal")
      if start == index && open.nonEmpty then joined.append(line.stripTrailing)
      else if start != index && open.isEmpty then
        result(start) = joined.result()
        joined.clear()
    if open.nonEmpty then throw FlowSyntaxError(start + 1, s"Unclosed bracket, expected '${open.head._1}'")
    result.toVector
