import lang.*
import lang.model.flow.FlowLiteral
import lang.model.FormosaType
import lang.parser.Parser
import testsupport.TestSupport.*

import java.nio.file.{Files, Path}

class ModuleSuite extends munit.FunSuite:
  /** Writes the files and loads the first one. */
  private def load(files: (String, String)*): Result[ProgramDef] =
    val dir = Files.createTempDirectory("formosa-modules-")
    files.foreach { (name, text) =>
      val path = dir.resolve(name)
      Files.createDirectories(path.getParent)
      Files.writeString(path, text.stripMargin)
    }
    ImportResolver.load(dir.resolve(files.head._1))

  private def rejects(expected: String, at: (String, Int))(files: (String, String)*): Unit =
    val report = expectFailure(load(files*))
    val text = render(report)
    assertEquals(report.diagnostics.size, 1, text)
    assert(text.contains(expected), text)
    val source = report.diagnostics.head.source.get
    assertEquals(Path.of(source.path).getFileName.toString -> source.line, at, text)

  private val texts = "texts.fz" ->
    """@module texts
      |const Limit = 20
      |enum Case
      |  Upper
      |  Lower
      |struct Span
      |  start: int
      |  size: int
      |flow length(text: string) -> n: int
      |  n = if text == "" then 0 else 2
      |  test counts
      |    expect length("ab") == 2
      |private flow trimmed(text: string) -> s: string
      |  s = text
      |flow fits(text: string) -> ok: bool
      |  ok = length(trimmed(text)) <= Limit
      |  test short
      |    expect fits("a")
      |private flow helper(n: int) -> r: int
      |  r = n + Limit
      |flow wrap(start: int) -> span: Span
      |  span = {start: helper(start), size: Limit}
      |flow opposite(value: Case) -> other: Case
      |  @ensures value == Case.Upper implies result == Case.Lower
      |  other =
      |    value match
      |      case Upper: Case.Lower
      |      case Lower: Case.Upper"""

  test("a prefix reaches the flows, blocks, types and constants of a module"):
    val program = unwrap(
      load(
        "main.fz" ->
          """@import texts.fz
            |struct Page
            |  span: texts.Span
            |  cases: list<texts.Case>
            |flow page(title: string) -> p: Page
            |  @requires texts.Limit > 0
            |  span: texts.Span = {start: texts.length(title), size: texts.Limit}
            |  p = {span: span, cases: list<texts.Case>[texts.Case.Upper]}
            |  test width
            |    expect page("ab").span == texts.wrap(2)
            |flow flip(value: texts.Case) -> r: texts.Case
            |  @ensures value == texts.Case.Lower implies result == texts.Case.Upper
            |  r = texts.opposite(value)
            |flow Main() -> ok: bool
            |  ok = texts.fits(text = "a") and f"{texts.length("abc")}" == "3"""",
        texts
      )
    )
    assertEquals(
      program.flows.map(_.name).toSet,
      Set(
        "texts.length",
        "texts.trimmed",
        "texts.fits",
        "texts.helper",
        "texts.wrap",
        "texts.opposite",
        "page",
        "flip",
        "Main"
      )
    )
    assertEquals(program.structs.map(_.name).toSet, Set("texts.Span", "Page"))
    assertEquals(program.enums.map(_.id), List("texts.Case"))
    assertEquals(program.constants.map(c => c.name -> c.value), List("texts.Limit" -> FlowLiteral.Int32(20)))
    assertEquals(program.structs.find(_.name == "Page").get.fields.head.tpe, FormosaType.Named("texts.Span"))
    val main = program.orderedFlows.find(_.name == "Main").get
    assertEquals(lang.model.flow.OrderedFlow.getCalleeNames(main), Set("texts.fits", "texts.length"))
    assertEquals(program.sources.flows("texts.length").line, 9)

  test("a statement can call a module"):
    val program = unwrap(
      load(
        "main.fz" -> """@import logs.fz
                       |flow Main() -> unit
                       |  logs.show("a")
                       |  for n in 0..2:
                       |    logs.show(f"{n}")
                       |  logs.show("b")""",
        "logs.fz" -> """@module logs
                       |@import std/runtime/terminal.fz
                       |flow show(text: string) -> unit
                       |  printLine(text)"""
      )
    )
    assertEquals(program.flows.find(_.name == "Main").get.effectiveEffects, Set("terminal.write"))

  test("a program can use names that a module also declares"):
    val program = unwrap(
      load(
        "main.fz" -> """@import texts.fz
                       |const Limit = 3
                       |struct Span
                       |  start: int
                       |  size: int
                       |flow length(text: string) -> n: int
                       |  n = Limit
                       |flow Main() -> n: int
                       |  span = {start: 1, size: 2}
                       |  n = length("a") + texts.length("a") + span.size + texts.wrap(1).size""",
        texts
      )
    )
    assert(Set("length", "texts.length").subsetOf(program.flows.map(_.name).toSet))

  test("a new declaration in a module can't change or break a program"):
    val main = "main.fz" -> """@import texts.fz
                              |struct Point
                              |  x: int
                              |flow trim(n: int) -> p: Point
                              |  value = {x: n}
                              |  p = value
                              |flow Main() -> n: int
                              |  n = trim(texts.length("a")).x"""
    val before = unwrap(load(main, texts))
    val grown =
      texts._1 -> (texts._2 + "\nstruct Point\n  x: int\nflow trim(n: int) -> r: int\n  r = n\nconst value = 1")
    val after = unwrap(load(main, grown))
    def flow(p: ProgramDef) = versioning.Fingerprint.hash(p.flows.filterNot(_.name.contains('.')))
    assertEquals(flow(after), flow(before))

  test("an unnamed file passes on the modules that it imports, but a module doesn't"):
    val all = "all.fz" -> "@import texts.fz\n@import inner.fz"
    val inner = "inner.fz" -> "@module inner\n@import deep.fz\nflow go() -> n: int\n  n = deep.one()"
    val deep = "deep.fz" -> "@module deep\nflow one() -> n: int\n  n = 1"
    def main(body: String) = "main.fz" -> s"@import all.fz\nflow Main() -> n: int\n  n = $body"
    unwrap(load(main("texts.length(\"a\") + inner.go()"), all, texts, inner, deep))
    rejects("The module 'deep' is not imported here. Import", "main.fz" -> 3)(
      main("deep.one()"),
      all,
      texts,
      inner,
      deep
    )

  test("a module sees shared names only from files that it imports"):
    val shared = "shared.fz" -> "flow twice(n: int) -> r: int\n  r = n * 2"
    val main = "main.fz" -> "@import shared.fz\n@import sums.fz\nflow Main() -> n: int\n  n = sums.four()"
    def sums(imports: String) = "sums.fz" -> s"@module sums\n${imports}flow four() -> n: int\n  n = twice(2)"
    unwrap(load(main, shared, sums("@import shared.fz\n")))
    rejects("'twice' is not imported here. Import", "sums.fz" -> 3)(main, shared, sums(""))

  test("private flows stay in their file"):
    def main(body: String) = "main.fz" -> s"@import texts.fz\n@import plain.fz\nflow Main() -> n: int\n  n = $body"
    val plain = "plain.fz" -> "private flow secret() -> n: int\n  n = 1\nflow open() -> n: int\n  n = secret()"
    unwrap(load(main("open()"), texts, plain))
    rejects("'texts.helper' is private to", "main.fz" -> 4)(main("texts.helper(1)"), texts, plain)
    rejects("'secret' is private to", "main.fz" -> 4)(main("secret()"), texts, plain)

  test("a local value hides a module, and the error says so"):
    def main(body: String) = "main.fz" -> s"@import texts.fz\nflow Main() -> n: int\n  texts = list<int>[1, 2]\n$body"
    unwrap(load(main("  n = texts.length"), texts))
    rejects("'texts' is a local value here, not the module", "main.fz" -> 4)(main("  n = texts.fits(\"a\")"), texts)
    rejects("'texts' is a local value here, so the result of 'texts.take' is not used", "main.fz" -> 4)(
      main("  texts.take(1)\n  n = 1"),
      texts
    )
    rejects("'texts' is a local value here, not the module", "main.fz" -> 4)(main("  texts.fits(1)\n  n = 1"), texts)

  test("unknown modules and names are reported once with advice"):
    def main(body: String) = "main.fz" -> s"@import texts.fz\nflow Main() -> n: int\n  n = $body"
    rejects("Unknown name or module 'words'", "main.fz" -> 3)(main("words.size(\"a\")"), texts)
    rejects("Did you mean 'texts.length'?", "main.fz" -> 3)(main("length(\"a\")"), texts)
    rejects("or flow 'texts.size'", "main.fz" -> 3)(main("texts.size(\"a\")"), texts)
    rejects("Unknown name 'texts.Max'", "main.fz" -> 3)(main("texts.Max"), texts)
    rejects("Write the type, such as x: texts.Span = {...}", "main.fz" -> 3)(main("{start: 1, size: 2}.size"), texts)
    rejects("Unknown type 'texts.Nope'", "main.fz" -> 3)(
      "main.fz" -> "@import texts.fz\nflow Main() -> n: int\n  a: texts.Nope = 1\n  n = 1",
      texts
    )

  test("two modules can't share a name"):
    rejects("Two modules have the name 'texts'", "other.fz" -> 1)(
      "main.fz" -> "@import texts.fz\n@import other.fz\nflow Main() -> n: int\n  n = 1",
      texts,
      "other.fz" -> "@module texts\nflow length() -> n: int\n  n = 1"
    )

  test("names that would clash in generated code are reserved"):
    rejects("'texts_size' starts with 'texts_', which is reserved for the module 'texts'", "main.fz" -> 2)(
      "main.fz" -> "@import texts.fz\nflow texts_size() -> n: int\n  n = 1\nflow Main() -> n: int\n  n = texts_size()",
      texts
    )
    rejects("Type 'texts' has the same name as the module in", "main.fz" -> 2)(
      "main.fz" -> "@import texts.fz\nenum texts\n  A\nflow Main() -> n: int\n  n = 1",
      texts
    )

  test("module headers and private are checked"):
    def fails(source: String, expected: String, line: Int): Unit =
      val report = expectFailure(Parser.parseProgramDef(source.stripMargin))
      assert(render(report).contains(expected), render(report))
      assertEquals(report.diagnostics.head.source.map(_.line), Some(line))
    fails("@module Texts\nflow a() -> n: int\n  n = 1", "Invalid module name 'Texts'", 1)
    fails("@module my_texts\nflow a() -> n: int\n  n = 1", "Invalid module name 'my_texts'", 1)
    fails("@module string\nflow a() -> n: int\n  n = 1", "'string' has another meaning in Formosa", 1)
    fails("@module a\n@module b\nflow a() -> n: int\n  n = 1", "A file can have only one '@module'", 2)
    fails("private struct A\n  x: int", "Only a flow can be private", 1)
    fails("private flow Main() -> n: int\n  n = 1", "'Main' starts the program and can't be private", 1)

  test("a module can be the main file and refer to itself with its prefix"):
    val program = unwrap(
      load("sums.fz" -> "@module sums\nflow one() -> n: int\n  n = 1\nflow Main() -> n: int\n  n = one() + sums.one()")
    )
    assertEquals(program.flows.map(_.name), List("sums.one", "Main"))

  private val pages = "pages.fz" ->
    """@module pages
      |struct Item
      |  @derives json as encode, decode
      |  n: int
      |static asset theme() -> string
      |  @content-type text/css
      |  body {}
      |static asset index() -> html
      |  @content-type text/html
      |  <style>{{ theme() }}</style><b>{{ user.name() }}</b>
      |asset card(title: string) -> html
      |  <style>{{ theme() }}</style><p>{{ title }}</p>"""

  test("derived codecs, static assets and templates use full names"):
    val program = unwrap(
      load(
        "main.fz" -> """@import pages.fz
                       |static asset site() -> string
                       |  @content-type text/css
                       |  {{ pages.theme() }}
                       |  a {}
                       |asset frame(body: html) -> html
                       |  <style>{{ pages.theme() }}</style>{{ body }}
                       |flow Main() -> page: html
                       |  text = pages.decode(site()).error
                       |  page = frame(pages.card(text))""",
        pages
      )
    )
    assertEquals(
      program.generatedCallables.map(_.name).toSet,
      Set("frame", "pages.card", "pages.encode", "pages.decode")
    )
    assert(program.structs.exists(_.name == "pages.ItemJsonResult"))
    val trace = unwrap(ProgramTrace.from(program))
    assertEquals(trace.staticAssets.keySet, Set("site", "pages.theme"))
    val contents = lang.compiler.AssetInliner.expand(program.staticAssets.map(a => a.name -> a.body.content).toMap)
    assertEquals(contents("site"), "body {}\n\na {}\n")
    assertEquals(contents("pages.index"), "<style>body {}\n</style><b>{{ user.name() }}</b>\n")

  test("wrong asset references are reported where they are written"):
    def main(body: String) = "main.fz" -> s"@import pages.fz\n$body\nflow Main() -> n: int\n  n = 1"
    def column(files: (String, String)*): Option[Int] = expectFailure(load(files*)).diagnostics.head.source.get.column
    val static = main("static asset a() -> string\n  @content-type text/css\n  b {{ pages.nope() }}")
    rejects("Unknown static asset 'pages.nope' in 'a'", "main.fz" -> 4)(static, pages)
    assertEquals(column(static, pages), Some(5))
    rejects("'pages.nope'", "main.fz" -> 3)(main("asset a() -> html\n  {{ pages.nope() }}"), pages)
    val broken = pages._1 -> (pages._2 + "\nasset bad() -> html\n  <style>{{ theme() }}</style>{{ missing }}")
    rejects("missing", "pages.fz" -> 14)(main(""), broken)
    assertEquals(column(main(""), broken), Some(31))
    val direct = "outer.fz" -> "@module outer\nasset a() -> html\n  <style>{{ pages.theme() }}</style>"
    rejects("The module 'pages' is not imported here", "outer.fz" -> 3)(
      "main.fz" -> "@import pages.fz\n@import outer.fz\nflow Main() -> n: int\n  n = 1",
      pages,
      direct
    )

  test("the library module counts characters and leaves other names free"):
    val program = unwrap(
      load(
        "main.fz" -> """@import std/strings.fz
                       |flow stringLength(text: string) -> n: int
                       |  n = strings.length(text)
                       |flow Main(text: string) -> n: int
                       |  n = stringLength(text)"""
      )
    )
    assertEquals(program.builtins.map(b => b.name -> b.effectiveEffects), List("strings.length" -> Set.empty))
