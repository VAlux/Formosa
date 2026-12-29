import _root_.backend.go.GoBackend
import entrypoint.Core
import lang.compiler.{Builder, TestRunner}
import lang.parser.Parser
import testsupport.TestSupport.*

import java.nio.file.{Files, Path}
import scala.sys.process.Process

/** Builds and runs programs that render HTML. */
class WebTemplateSuite extends munit.FunSuite:
  private def project(source: String, files: (String, String)*): Path =
    val dir = Files.createTempDirectory("formosa-web-")
    files.foreach((name, content) => Files.writeString(dir.resolve(name), content))
    Files.writeString(dir.resolve("main.fz"), source.stripMargin)
    dir

  /** Moves the binary to an empty directory first, so it can only use what is inside it. */
  private def run(source: String, files: (String, String)*)(args: String*): String =
    val dir = project(source, files*)
    unwrap(Builder.build(Core(GoBackend, dir))(unwrap(Parser.parseProgramDef(dir.resolve("main.fz")))))
    val binary = Files.createTempDirectory("formosa-web-moved-").resolve("app")
    Files.move(dir.resolve("build/go/main"), binary)
    Process(binary.toString +: args).!!.stripLineEnd

  private def check(source: String, files: (String, String)*): Unit =
    val dir = project(source, files*)
    unwrap(TestRunner.run(Core(GoBackend, dir))(unwrap(Parser.parseProgramDef(dir.resolve("main.fz")))))

  test("html values keep their text through structs, lists and output"):
    val source =
      """@import std/foundation.fz
        |
        |struct Card
        |  body: html
        |
        |flow pick(cards: list<Card>) -> out: html
        |  out = cards[0].body
        |
        |  test compares html
        |    expect pick([{body: trustedHtml("<b>")}]) == trustedHtml("<b>")
        |    expect htmlText(pick([{body: trustedHtml("<b>")}])) == "<b>"
        |
        |flow Main(text: string) -> out: html
        |  out = pick([{body: trustedHtml(text)}])
        |"""
    check(source)
    assertEquals(run(source)("<p>"), "<p>")

  test("templates escape each value for its place"):
    val template =
      """<a href="{{ link }}" title="{{ card.title }}">{{ card.title }}</a>
        |<b data-card="{{json card}}">{{ card.count }} {{ card.price }} {{ card.open }}</b>
        |<ul>{{ rows }}</ul>
        |<script>a = {{json card}}; b = {{json card}}</script>""".stripMargin
    val source =
      """@import std/foundation.fz
        |@asset card.html as card(card: Card, link: string, rows: list<html>)
        |
        |struct Card
        |  title: string
        |  count: int
        |  price: double
        |  open: bool
        |
        |flow Main(title: string, link: string) -> out: html
        |  out = card({title: title, count: 3, price: 1.5, open: true}, link, [trustedHtml("<li>"), trustedHtml("<hr>")])
        |"""
    val title = "<script>alert('1')</script>"
    val escaped = "&lt;script&gt;alert(&#39;1&#39;)&lt;/script&gt;"
    val json = """{"title":"\u003cscript\u003ealert('1')\u003c/script\u003e","count":3,"price":1.5,"open":true}"""
    val attribute = json.replace("\"", "&#34;").replace("'", "&#39;")
    assertEquals(
      run(source, "card.html" -> template)(title, "javascript:alert(1)"),
      s"""<a href="#" title="$escaped">$escaped</a>
         |<b data-card="$attribute">3 1.5 true</b>
         |<ul><li><hr></ul>
         |<script>a = $json; b = $json</script>""".stripMargin
    )

  test("links keep only known schemes"):
    val cases = List(
      "/a?b=1&c=2" -> "/a?b=1&amp;c=2",
      "https://example.com/a:b" -> "https://example.com/a:b",
      "MAILTO:a@example.com" -> "MAILTO:a@example.com",
      "page#a:b" -> "page#a:b",
      " JavaScript:alert(1)" -> "#",
      "java\\tscript:alert(1)" -> "#",
      ":alert(1)" -> "#",
      "data:text/html,a" -> "#"
    )
    val expects = cases.map((in, out) => s"""    expect htmlText(link("$in")) == "<a href='$out'>"""").mkString("\n")
    check(
      s"""@import std/foundation.fz
         |@asset link.html as template(to: string)
         |
         |flow link(to: string) -> out: html
         |  out = template(to)
         |
         |  test schemes
         |$expects
         |""",
      "link.html" -> "<a href='{{ to }}'>"
    )

  test("long assets keep characters outside ASCII"):
    val content = "ab" + "€😀" * 2000
    assertEquals(run("@asset a.txt as text\n\nflow Main() -> out: string\n  out = text()", "a.txt" -> content)(), content)

  test("flows build pages from inline templates, and tests can call them"):
    val source =
      """@import std/foundation.fz
        |
        |asset row(title: string, n: int) -> html
        |  <li id="row-{{ n }}">{{ title }}</li>
        |
        |asset page(rows: list<html>) -> html
        |  <ul>{{ rows }}</ul>
        |
        |flow rows(titles: list<string>) -> out: html
        |  var items: list<html> = []
        |  for title in titles:
        |    items := items + [row(title, items.length + 1)]
        |  out = page(items)
        |
        |  test escapes titles
        |    expect htmlText(rows(["<b>", "c"])) == "<ul><li id=\"row-1\">&lt;b&gt;</li><li id=\"row-2\">c</li></ul>"
        |    expect rows([]) == trustedHtml("<ul></ul>")
        |
        |flow Main(title: string) -> out: html
        |  out = rows([title])
        |"""
    check(source)
    assertEquals(run(source)("a & b"), "<ul><li id=\"row-1\">a &amp; b</li></ul>")

  test("static assets are inside the binary, and tests can read them"):
    val source =
      """@import std/foundation.fz
        |
        |static asset styles()
        |  @content-type text/css
        |  p { content: "é" }
        |
        |static asset footer() -> html
        |  @content-type text/html
        |  <p>`${styles()}`</p>
        |
        |asset page(end: html) -> html
        |  <style>{{ styles() }}</style>{{ end }}
        |
        |flow whole() -> out: html
        |  out = page(footer())
        |
        |  test includes both
        |    expect htmlText(whole()) == "<style>p { content: \"é\" }\n</style><p>`${styles()}`</p>\n"
        |
        |flow Main() -> out: html
        |  out = whole()
        |"""
    check(source)
    assertEquals(run(source)(), "<style>p { content: \"é\" }\n</style><p>`${styles()}`</p>\n")
