import lang.model.FormosaType
import lang.parser.Parser
import testsupport.TestSupport.*

class InlineTemplateSuite extends munit.FunSuite:
  private def parse(source: String) = Parser.parseProgramDef(source.stripMargin)

  private def rejects(source: String, message: String, line: Int, column: Option[Int] = None)(using
      munit.Location
  ): Unit =
    val report = expectFailure(parse(source))
    val first = report.diagnostics.head
    assert(first.message.contains(message), render(report))
    assertEquals(first.source.map(_.line), Some(line), render(report))
    column.foreach(c => assertEquals(first.source.flatMap(_.column), Some(c), render(report)))

  test("parses a template with literal content"):
    val source =
      """asset row(title: string) -> html
        |
        |  <li>
        |    // {{ title }}
        |
        |  @media test
        |  </li>
        |
        |flow Main(title: string) -> page: html
        |  page = row(title)
        |"""
    val asset = unwrap(parse(source)).generatedCallables.head
    assertEquals(asset.content, "<li>\n  // {{ title }}\n\n@media test\n</li>")
    assertEquals(asset.output.tpe, FormosaType.Html)

  test("the result type is optional and inputs can be structs"):
    unwrap(parse(
      """asset card(item: Item)
        |  <p>{{ item.name }}</p>
        |
        |struct Item
        |  name: string
        |
        |flow Main(name: string) -> page: html
        |  page = card({name: name})
        |"""
    ))

  test("a problem points to the placeholder"):
    rejects("asset a(s: string) -> html\n\n  <p>\n  <b {{ s }}></b></p>", "Asset 'a': Values can't be used inside a tag", 4, Some(6))
    rejects("asset a(s: string) -> html\n  <p>\n  <b", "a tag is never closed", 3)

  test("an asset that isn't HTML points to static asset"):
    rejects("asset a() -> string\n  <p>", "static asset", 1)
    rejects("asset a()\n  @content-type text/css\n  p {}", "static asset", 2)
    rejects("asset a() -> html\n\nflow x() -> n: int\n  n = 1", "needs content", 1)

  test("names must be unique"):
    rejects("asset a() -> html\n  <p>\n\nflow a() -> n: int\n  n = 1", "conflicts with an existing", 1)
