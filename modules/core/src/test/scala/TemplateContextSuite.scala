import lang.model.GeneratedCallableDef.Asset
import lang.model.{FormosaType, Port}
import lang.source.{SourceTemplateEngine, TemplatePart}
import lang.source.TemplatePart.*

/** Checks which values a template accepts in each place, and how it escapes them. */
class TemplateContextSuite extends munit.FunSuite:
  private val inputs = List(
    Port("s", FormosaType.String),
    Port("n", FormosaType.Int32),
    Port("page", FormosaType.Html),
    Port("rows", FormosaType.ListOf(FormosaType.Html)),
    Port("words", FormosaType.ListOf(FormosaType.String))
  )

  private def compile(content: String, path: String = "page.html") =
    SourceTemplateEngine.compile(Asset("page", path, content, inputs, templated = true), Nil)

  private def values(content: String, path: String = "page.html")(using munit.Location): List[TemplatePart] =
    compile(content, path) match
      case Right(parts)   => parts.filterNot(_.isInstanceOf[Text])
      case Left(problems) => fail(s"$content: ${problems.map(_.message).mkString("; ")}")

  private def rejects(content: String, message: String, path: String = "page.html")(using munit.Location): Unit =
    compile(content, path) match
      case Right(_) => fail(s"accepted $content")
      case Left(problems) =>
        assert(problems.exists(_.message.contains(message)), s"$content: ${problems.map(_.message).mkString("; ")}")

  private val s = List("s")
  private val text = Escaped(s, FormosaType.String)
  private def json(escaped: Boolean) = Json(s, FormosaType.String, escaped)

  test("text accepts scalars and markup"):
    val all = "a < b <!-- note --><p class=\"x\" hidden>{{ s }} {{n}} {{page}} {{ rows }} {{json s}}</p>"
    assertEquals(
      values(all),
      List(text, Escaped(List("n"), FormosaType.Int32), Markup(List("page"), false), Markup(List("rows"), true), json(true))
    )
    rejects("{{ words }}", "found list<string>")
    rejects("{{ missing }}", "Unknown asset input 'missing'")

  test("elements that hold text reject markup"):
    assertEquals(values("<title>{{ s }}</title><textarea>{{ s }}</textarea>"), List(text, text))
    rejects("<title>{{ page }}</title>", "inside <title>")

  test("attributes need quotes and plain values"):
    assertEquals(values("<p class='a {{ s }}' data-x=\"{{json s}}\">"), List(text, json(true)))
    rejects("<p class={{ s }}>", "without quotes")
    rejects("<p title=\"{{ page }}\">", "in an attribute")
    rejects("<p {{ s }}>", "inside a tag")
    rejects("<{{ s }}>", "inside a tag")
    rejects("<p {{ s }}=\"a\">", "inside a tag")

  test("attributes that hold scripts, styles or documents take no values"):
    for name <- List("onclick", "ONCLICK", "style", "srcdoc", "srcset") do
      rejects(s"<p $name=\"{{ s }}\">", s"attribute '${name.toLowerCase}'")
      rejects(s"<p $name=\"{{json s}}\">", s"attribute '${name.toLowerCase}'")
    rejects("<svg><set attributeName='href' to='{{ s }}'/></svg>", "<set>")

  test("a value at the start of a link is checked at run time"):
    assertEquals(values("<a href=\"{{ s }}\">"), List(Link(s)))
    assertEquals(values("<a xlink:href=\"{{ s }}\">"), List(Link(s)))
    assertEquals(values("<a href=\"{{ s }}/{{ s }}\">"), List(Link(s), text))
    assertEquals(values("<a href=\"/tasks/{{ s }}\">"), List(text))
    assertEquals(values("<a href=\"https:{{ s }}\">"), List(text))
    assertEquals(values("<a href=\"{{ s }}{{ s }}\">"), List(Link(s), Link(s)))
    assertEquals(values("<p title=\"{{ s }}:{{ s }}\">"), List(text, text))
    rejects("<a href=\"{{ s }}:{{ s }}\">", "scheme")
    rejects("<a href=\"javascript:{{ s }}\">", "starts with 'javascript:'")
    rejects("<a href=\" Java\tScript:go({{ s }})\">", "starts with 'javascript:'")
    rejects("<a href=\"{{json s}}\">", "JSON can't be used in a link")

  test("scripts accept JSON where an expression can stand"):
    val accepted = List(
      "a = {{json s}};",
      "// it's\na = {{json s}}",
      "/* ' */ a = {{json s}}",
      "a = 'it\\'s' + {{json s}}",
      "a = `x ${ {{json s}} } y` + 1",
      "a = `${ {b: `'`}.b }` + {{json s}}",
      "a = /[/'\"]/.test(b) || {{json s}}",
      "a = b / 2; c = '/'; d = {{json s}}",
      "return /'/.test({{json s}})"
    )
    accepted.foreach(code => assertEquals(values(s"<script>$code</script>"), List(json(false)), code))
    rejects("<script>a = {{ s }}</script>", "{{json s}}")
    rejects("<script>a = '{{json s}}'</script>", "script string")
    rejects("<script>a = `{{json s}}`</script>", "script string")
    rejects("<script>// {{json s}}\n</script>", "script comments")
    rejects("<script>a = /{{json s}}/</script>", "regular expression")

  test("a script ends only at its closing tag"):
    assertEquals(values("<script>a = '<p>'</script><p>{{ s }}"), List(text))
    assertEquals(values("<script>a = \"</SCRIPT ><p>{{ s }}"), List(text))
    assertEquals(values("<script src=\"{{ s }}\"></script>{{ s }}"), List(Link(s), text))

  test("styles, comments and other raw elements take no values"):
    rejects("<style>a { color: {{ s }} }</style>", "in styles")
    rejects("<style>a { color: {{json s}} }</style>", "in styles")
    rejects("<!-- {{ s }} -->", "in comments")
    rejects("<iframe>{{ s }}</iframe>", "inside <iframe>")

  test("a template ends where it started"):
    rejects("<p class=\"a", "a tag is never closed")
    rejects("<script>a = 1", "<script> is never closed")
    rejects("<!-- a", "a comment is never closed")

  test("script and style files start in their own language"):
    assertEquals(values("const a = {{json s}}", "app.js"), List(json(false)))
    rejects("const a = {{ s }}", "{{json s}}", "app.js")
    rejects("a { color: {{ s }} }", "in styles", "app.css")

  test("mistakes in placeholders are explained"):
    rejects("{{{ s }}}", "Expected a name")
    rejects("{{ s", "no closing")
    rejects("{{ s + 1 }}", "Expected a name")
    rejects("{{ s.length }}", "Can't read field 'length' of string")

  test("a problem points to its placeholder"):
    val content = "<p>{{ s }}</p>\n<p {{ s }}>"
    assertEquals(compile(content).left.map(_.map(_.offset)), Left(List(content.lastIndexOf("{{"))))
