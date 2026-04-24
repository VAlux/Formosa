package lang.model

import lang.{InterpPath, InterpPathSegment, PromptPart}

import scala.collection.mutable.ListBuffer

final case class PromptTemplate(parts: List[PromptPart]) derives CanEqual:
  def canonical: String =
    parts
      .map {
        case PromptPart.Text(value) =>
          "text:" + value
            .replace("\\", "\\\\")
            .replace("|", "\\|")
        case PromptPart.Interpolation(path) => s"interp:${path.canonical}"
      }
      .mkString("|")

object PromptTemplate:
  val empty: PromptTemplate = PromptTemplate(Nil)

  def parse(text: String): PromptTemplate =
    val parts = ListBuffer.empty[PromptPart]
    val current = new StringBuilder
    var idx = 0

    def flushText(): Unit =
      if current.nonEmpty then
        parts += PromptPart.Text(current.result())
        current.clear()

    while idx < text.length do
      if text.startsWith("\\${", idx) then
        current.append("${")
        idx += 3
      else if text.startsWith("${", idx) then
        flushText()
        val end = text.indexOf('}', idx + 2)
        if end < 0 then sys.error("Unclosed prompt interpolation")
        val body = text.substring(idx + 2, end)
        if body.isBlank then sys.error("Empty prompt interpolation")
        parts += PromptPart.Interpolation(parsePath(body))
        idx = end + 1
      else
        current.append(text.charAt(idx))
        idx += 1

    flushText()
    PromptTemplate(parts.toList)

  private def parsePath(raw: String): InterpPath =
    val text = raw.trim
    if text.isEmpty then sys.error("Empty prompt interpolation")
    if text.exists(_.isWhitespace) then sys.error(s"Whitespace is not allowed inside prompt interpolation '$raw'")

    var idx = 0

    def parseIdent(): String =
      if idx >= text.length || !(text.charAt(idx).isLetter || text.charAt(idx) == '_') then
        sys.error(s"Invalid prompt interpolation path '$raw'")
      val start = idx
      idx += 1
      while idx < text.length && (text.charAt(idx).isLetterOrDigit || text.charAt(idx) == '_') do idx += 1
      text.substring(start, idx)

    val root = parseIdent()
    val segments = ListBuffer.empty[InterpPathSegment]

    while idx < text.length do
      text.charAt(idx) match
        case '.' =>
          idx += 1
          segments += InterpPathSegment.Field(parseIdent())
        case '[' =>
          idx += 1
          val start = idx
          while idx < text.length && text.charAt(idx).isDigit do idx += 1
          if start == idx || idx >= text.length || text.charAt(idx) != ']' then
            sys.error(s"Invalid prompt interpolation index in '$raw'")
          segments += InterpPathSegment.Index(text.substring(start, idx).toInt)
          idx += 1
        case _ =>
          sys.error(s"Invalid prompt interpolation path '$raw'")

    InterpPath(root, segments.toList)
