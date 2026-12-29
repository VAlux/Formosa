import lang.ProgramTrace
import lang.model.AssetReferences
import lang.parser.Parser
import testsupport.TestSupport.*

class AssetReferenceSuite extends munit.FunSuite:
  private def parse(source: String) = Parser.parseProgramDef(source.stripMargin)

  private def problems(source: String): List[(String, Option[Int])] =
    expectFailure(parse(source)).diagnostics.toList.map(d => d.message -> d.source.map(_.line))

  private val styles = "static asset styles()\n  @content-type text/css\n\n  p { margin: 0 }\n\n"

  test("an unknown reference is reported at its line"):
    assertEquals(
      problems("static asset page()\n  @content-type text/html\n\n  <p>\n  {{ missing() }}"),
      List("Unknown static asset 'missing' in 'page'" -> Some(5))
    )
    assertEquals(
      problems("asset page() -> html\n  <p>\n  {{ missing() }}"),
      List("Asset 'page': Unknown static asset 'missing'" -> Some(3))
    )

  test("assets can't include each other in a cycle"):
    val source =
      """static asset a()
        |  @content-type text/html
        |  {{ b() }}
        |
        |static asset b()
        |  @content-type text/html
        |  {{ a() }}
        |"""
    assertEquals(problems(source), List("Static assets can't include each other in a cycle: a -> b -> a" -> Some(1)))

  test("templates include static assets, even inside styles and scripts"):
    val program = unwrap(parse(
      styles +
        """static asset code()
          |  @content-type text/javascript
          |  const a = `${styles()}`; {{ a: 1 }}
          |
          |asset page(title: string) -> html
          |  <style>{{ styles() }}</style><script>{{ code() }} b = {{json title}}</script>
          |
          |flow Main(title: string) -> out: html
          |  out = page(title)
          |"""
    ))
    assertEquals(unwrap(ProgramTrace.from(program)).staticAssets.keySet, Set("styles", "code"))

  test("an included asset counts as part of the template"):
    val open = "static asset head()\n  @content-type text/html\n  <script>a = `\n\n"
    assertEquals(
      problems(open + "asset page(s: string) -> html\n  {{ head() }}{{json s}}`</script>").map(_._1),
      List("Asset 'page': Values can't be used inside a script string. Write ${ {{json value}} } instead")
    )

  test("references in the old syntax are listed"):
    val program = unwrap(parse(
      styles + "static asset page()\n  @content-type text/html\n  <style>\n  ${styles()} ${other()}</style>\n\nflow Main() -> out: string\n  out = page()"
    ))
    val outdated = AssetReferences.outdated(program)
    assertEquals(outdated.map(d => d.source.map(_.line)), List(Some(9)))
    assert(outdated.head.message.contains("{{ styles() }}"), outdated.head.message)
