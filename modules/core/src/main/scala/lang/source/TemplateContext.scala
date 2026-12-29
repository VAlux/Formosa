package lang.source

/** Place in a template where a value is inserted. It decides which values are safe there and how to escape them. */
enum TemplateContext derives CanEqual:
  /** Between tags, where markup is allowed. */
  case Text

  /** Inside an element such as `title` that holds only text. */
  case PlainText(element: String)

  /** Inside a quoted attribute. */
  case Attribute

  /** Inside a quoted attribute that holds a link. The value can choose the scheme when `leading` is true. */
  case Link(leading: Boolean)

  /** Where a script expects an expression. */
  case Script

  /** Where no value is safe. `place` completes the sentence "Values can't be used ...". */
  case Closed(place: String)

/** Follows the structure of an HTML template, so that every placeholder has a known context.
  *
  * This is a guard for templates that authors write, not a validating parser. It accepts loose markup, as browsers do,
  * and only has to be right about where text, tags, attributes, scripts and styles begin and end.
  */
private[source] final class TemplateScanner(start: TemplateScanner.Start):
  import TemplateScanner.*

  private var state: State = start match
    case Start.Html   => State.Text
    case Start.Script => State.Raw("script", closes = false)
    case Start.Style  => State.Raw("style", closes = false)
  private var script = ScriptScanner()
  private var tag = ""

  /** Fixed text at the start of the current link, up to its scheme. */
  private var prefix = ""

  def context: TemplateContext = state match
    case State.Text => TemplateContext.Text
    case State.Raw("script", _) =>
      script.blocked.fold(TemplateContext.Script)(place => TemplateContext.Closed(place))
    case State.Raw("style", _)                          => TemplateContext.Closed("in styles")
    case State.Raw(element @ ("title" | "textarea"), _) => TemplateContext.PlainText(element)
    case State.Raw(element, _)                          => TemplateContext.Closed(s"inside <$element>")
    case State.Comment                                  => TemplateContext.Closed("in comments")
    case State.Quoted(_, name, link)                    => quoted(name, link)
    case State.BeforeValue(_) | State.Unquoted =>
      TemplateContext.Closed("in an attribute without quotes. Write name=\"{{ value }}\"")
    case _ => TemplateContext.Closed("inside a tag. Put them in text or in a quoted attribute")

  private def quoted(name: String, link: Link): TemplateContext =
    if name.startsWith("on") then TemplateContext.Closed(s"in the script attribute '$name'")
    else if closedAttributes(name) then TemplateContext.Closed(s"in the attribute '$name'")
    else if tag == "set" || tag.startsWith("animate") then TemplateContext.Closed(s"in attributes of <$tag>")
    else if link == Link.Unsafe && linkAttributes(name) then
      TemplateContext.Closed(s"in a link that starts with '$prefix:'")
    else if linkAttributes(name) then TemplateContext.Link(leading = link != Link.Settled)
    else TemplateContext.Attribute

  /** Records that a value was inserted at the current position. */
  def value(): Unit = state match
    case State.Quoted(mark, name, Link.Fixed)                   => state = State.Quoted(mark, name, Link.Dynamic)
    case State.Raw("script", _)                                 => script.value()
    case _                                                      => ()

  /** Why the template can't end here, or none. Markup around it would otherwise change its meaning. */
  def unfinished: Option[String] = (start, state) match
    case (Start.Html, State.Text) | (Start.Script | Start.Style, _) => None
    case (_, State.Raw(element, _))                                 => Some(s"<$element> is never closed")
    case (_, State.Comment)                                         => Some("a comment is never closed")
    case _                                                          => Some("a tag is never closed")

  /** Reads fixed text. Returns a problem and its offset in `text`, or none. */
  def text(text: String): Option[(String, Int)] =
    var problem = Option.empty[(String, Int)]
    var i = 0
    while i < text.length do
      val c = text(i)
      state match
        case State.Text => if c == '<' then state = State.Open
        case State.Open =>
          if text.startsWith("!--", i) then
            state = State.Comment
            i += 2
          else if c == '!' || c == '?' then state = State.Declaration
          else if c == '/' then state = State.TagName("", closing = true)
          else if c.isLetter then state = State.TagName(c.toLower.toString, closing = false)
          else if c != '<' then state = State.Text
        case State.Declaration => if c == '>' then state = State.Text
        case State.Comment =>
          if text.startsWith("-->", i) then
            state = State.Text
            i += 2
        case State.TagName(name, closing) =>
          if c.isWhitespace || c == '/' || c == '>' then
            tag = if closing then "" else name
            state = State.InTag
            i -= 1
          else state = State.TagName(name + c.toLower, closing)
        case State.InTag =>
          if c == '>' then
            state = if rawElements(tag) then State.Raw(tag, closes = true) else State.Text
            script = ScriptScanner()
          else if !c.isWhitespace && c != '/' then state = State.AttributeName(c.toLower.toString)
        case State.AttributeName(name) =>
          if c == '=' then state = State.BeforeValue(name)
          else if c == '>' || c == '/' then
            state = State.InTag
            i -= 1
          else if c.isWhitespace then state = State.AfterName(name)
          else state = State.AttributeName(name + c.toLower)
        case State.AfterName(name) =>
          if c == '=' then state = State.BeforeValue(name)
          else if !c.isWhitespace then
            state = State.InTag
            i -= 1
        case State.BeforeValue(name) =>
          if c == '"' || c == '\'' then
            prefix = ""
            state = State.Quoted(c, name.drop(name.lastIndexOf(':') + 1), Link.Fixed)
          else if c == '>' then
            state = State.InTag
            i -= 1
          else if !c.isWhitespace then state = State.Unquoted
        case State.Unquoted =>
          if c == '>' || c.isWhitespace then
            state = State.InTag
            i -= 1
        case State.Quoted(mark, name, link) =>
          if c == mark then state = State.InTag
          else if link == Link.Fixed || link == Link.Dynamic then
            if "/?#".contains(c) then state = State.Quoted(mark, name, Link.Settled)
            else if c == ':' then
              if link == Link.Dynamic && linkAttributes(name) && problem.isEmpty then
                problem = Some("A value can't choose the scheme of a link. Put the whole link in the value" -> i)
              val unsafe = link == Link.Fixed && unsafeSchemes(prefix)
              state = State.Quoted(mark, name, if unsafe then Link.Unsafe else Link.Settled)
            else if !c.isWhitespace && !c.isControl then prefix += c.toLower
        case State.Raw(element, closes) =>
          val after = i + 2 + element.length
          val end = closes && text.regionMatches(true, i, s"</$element", 0, element.length + 2) &&
            (after >= text.length || text(after).isWhitespace || "/>".contains(text(after)))
          if end then
            tag = ""
            state = State.InTag
            i = after - 1
          else if element == "script" then i = script.read(text, i) - 1
      i += 1
    problem

object TemplateScanner:
  /** Language at the start of a template file. */
  enum Start derives CanEqual:
    case Html, Script, Style

  /** Who chose the scheme of a link so far. After `/`, `?`, `#` or `:` nothing can change it. In an unsafe scheme the
    * rest of the link is a script or a document.
    */
  private enum Link derives CanEqual:
    case Fixed, Dynamic, Settled, Unsafe

  private val unsafeSchemes = Set("javascript", "vbscript", "data")

  private enum State derives CanEqual:
    case Text, Open, Declaration, Comment, InTag, Unquoted
    case TagName(name: String, closing: Boolean)
    case AttributeName(name: String)
    case AfterName(name: String)
    case BeforeValue(name: String)
    case Quoted(mark: Char, name: String, link: Link)

    /** Text that ends only at the closing tag of `element`, or never when a whole file is one script or style. */
    case Raw(element: String, closes: Boolean)

  /** Elements whose content isn't parsed as markup. */
  private val rawElements =
    Set("script", "style", "title", "textarea", "xmp", "iframe", "noembed", "noframes", "noscript", "plaintext")

  private val linkAttributes = Set(
    "href", "src", "action", "formaction", "cite", "poster", "background", "data", "ping", "manifest", "longdesc",
    "usemap", "codebase", "classid", "archive", "profile", "icon"
  )

  /** Attributes that hold a style, a document or several links. */
  private val closedAttributes = Set("style", "srcdoc", "srcset", "imagesrcset")

/** Follows strings, comments and regular expressions in JavaScript, because a value is safe only as an expression. */
private final class ScriptScanner:
  import ScriptScanner.*

  /** The innermost construct first. */
  private var open = List(Mode.Code(0))
  private var word = ""
  private var regexAllowed = true

  def blocked: Option[String] = open.head match
    case Mode.Code(_)                => None
    case Mode.Quote(_)               => Some("inside a script string. Write {{json value}} without quotes")
    case Mode.Template               => Some("inside a script string. Write ${ {{json value}} } instead")
    case Mode.LineNote | Mode.Note   => Some("in script comments")
    case Mode.Regex(_)               => Some("inside a regular expression")

  def value(): Unit =
    word = ""
    regexAllowed = false

  /** Reads the character at `i` and returns the next position. */
  def read(text: String, i: Int): Int =
    val c = text(i)
    def replace(mode: Mode): Unit = open = mode :: open.tail
    def leave(): Unit =
      open = open.tail
      value()
    open.head match
      case Mode.Code(depth) =>
        if text.startsWith("//", i) then open ::= Mode.LineNote
        else if text.startsWith("/*", i) then
          open ::= Mode.Note
          return i + 2
        else if c == '/' && (regexAllowed || keywords(word)) then open ::= Mode.Regex(inClass = false)
        else if c == '"' || c == '\'' then open ::= Mode.Quote(c)
        else if c == '`' then open ::= Mode.Template
        else if c == '}' && depth == 0 && open.size > 1 then leave()
        else if c.isLetterOrDigit || c == '_' || c == '$' then
          val continues = i > 0 && (text(i - 1).isLetterOrDigit || text(i - 1) == '_' || text(i - 1) == '$')
          word = if continues then word + c else c.toString
          regexAllowed = false
        else if !c.isWhitespace then
          if c == '{' then replace(Mode.Code(depth + 1))
          if c == '}' then replace(Mode.Code((depth - 1).max(0)))
          word = ""
          regexAllowed = c != ')' && c != ']'
      case Mode.Quote(mark) =>
        if c == '\\' then return i + 2
        if c == mark || c == '\n' then leave()
      case Mode.Template =>
        if c == '\\' then return i + 2
        if c == '`' then leave()
        else if text.startsWith("${", i) then
          open ::= Mode.Code(0)
          word = ""
          regexAllowed = true
          return i + 2
      case Mode.LineNote => if c == '\n' then open = open.tail
      case Mode.Note =>
        if text.startsWith("*/", i) then
          open = open.tail
          return i + 2
      case Mode.Regex(inClass) =>
        if c == '\\' then return i + 2
        if c == '[' then replace(Mode.Regex(inClass = true))
        else if c == ']' then replace(Mode.Regex(inClass = false))
        else if (c == '/' && !inClass) || c == '\n' then leave()
    i + 1

private object ScriptScanner:
  enum Mode derives CanEqual:
    /** `depth` counts open braces, so that the end of `${...}` is known. */
    case Code(depth: Int)
    case Quote(mark: Char)
    case Template, LineNote, Note
    case Regex(inClass: Boolean)

  /** Words that end no expression, so a slash after them starts a regular expression. */
  val keywords: Set[String] =
    Set("return", "typeof", "case", "in", "of", "do", "else", "void", "delete", "throw", "new", "instanceof", "yield", "await")
