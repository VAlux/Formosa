import lang.model.flow.{Flow, FlowExpr, FlowLiteral, FlowStmt}
import lang.model.{AssetContentType, BlockDef, BlockKind, FormosaType, OrderedAtom, OrderedStmt, OrderedValue}
import lang.parser.Parser
import lang.{CallId, DiagnosticDomain, FieldDef, InterpPath, InterpPathSegment, LoopBinding, LoopBody, MatchArm, OrderedLoopBinding, OrderedRegion, Port, PromptPart, StructDef}
import lang.ProgramDef
import lang.model.test.{TestAssertion, TestCompareOp, TestStmt}
import java.nio.file.{Files, Paths}
import testsupport.TestSupport.*

class ParserSuite extends munit.FunSuite:
  /** Equality ignores the types of ordered statements, so the expected ones can have any. */
  private given FormosaType = FormosaType.Unit

  private def parse(src: String): ProgramDef = unwrap(Parser.parseProgramDef(src))

  test("parses static and parameterized file-backed asset directives"):
    val dir = Files.createTempDirectory("formosa-web-parser-")
    Files.createDirectories(dir.resolve("web"))
    Files.writeString(dir.resolve("web/app.css"), "body { color: red; }\n")
    Files.writeString(dir.resolve("web/index.html"), "<h1>{{ model.title }}</h1>\n")
    val main = dir.resolve("main.fz")
    Files.writeString(
      main,
      """@asset web/app.css as appCss
        |@asset web/index.html as renderIndex(model: PageModel)
        |
        |struct PageModel
        |  title: string
        |
        |flow Main() -> body: string
        |  body = renderIndex({"title": "Hello"})
        |""".stripMargin
    )

    val p = unwrap(Parser.parseProgramDef(main))
    assertEquals(p.generatedCallables.map(_.name), List("appCss", "renderIndex"))
    assertEquals(p.generatedCallables.head.content, "body { color: red; }\n")
    assertEquals(p.sources.generatedCallables("renderIndex").line, 2)

  test("reports parameterized asset placeholder type errors"):
    val dir = Files.createTempDirectory("formosa-web-template-error-")
    Files.createDirectories(dir.resolve("web"))
    Files.writeString(dir.resolve("web/index.html"), "<h1>{{ model.count }}</h1>\n")
    val main = dir.resolve("main.fz")
    Files.writeString(
      main,
      """@asset web/index.html as renderIndex(model: PageModel)
        |
        |struct PageModel
        |  count: int
        |
        |flow Main() -> body: string
        |  body = renderIndex({"count": 1})
        |""".stripMargin
    )

    val report = expectFailure(Parser.parseProgramDef(main))
    assertEquals(report.diagnostics.head.domain, DiagnosticDomain.parsing)
    assert(report.diagnostics.head.message.contains("must be string"), render(report))
    assertEquals(report.diagnostics.head.source.map(_.line), Some(1))

  test("parses LLM asset block with html content-type"):
    val p = parse(
      """asset indexHtml() -> body: string
        |  @content-type text/html
        |
        |  Produce a small HTML5 document with the title "Demo".
        |
        |flow Main() -> body: string
        |  body = indexHtml()
        |""".stripMargin
    )
    val asset = p.blocks.find(_.name == "indexHtml").getOrElse(fail("indexHtml not parsed"))
    assertEquals(asset.kind, BlockKind.Asset(AssetContentType.Html, ""))
    assertEquals(asset.output, Port("body", FormosaType.String))
    assert(!asset.description.contains("@content-type"), s"description still contains directive: ${asset.description}")

  test("LLM asset block accepts css and js content types"):
    val css = parse(
      """asset styles() -> body: string
        |  @content-type text/css
        |
        |  Plain styles.
        |
        |flow Main() -> body: string
        |  body = styles()
        |""".stripMargin
    )
    assertEquals(css.blocks.find(_.name == "styles").map(_.kind), Some(BlockKind.Asset(AssetContentType.Css, "")))

    val js = parse(
      """asset script() -> body: string
        |  @content-type text/javascript
        |
        |  A vanilla script.
        |
        |flow Main() -> body: string
        |  body = script()
        |""".stripMargin
    )
    assertEquals(js.blocks.find(_.name == "script").map(_.kind), Some(BlockKind.Asset(AssetContentType.JavaScript, "")))

  test("LLM asset block captures @path directive"):
    val p = parse(
      """asset indexHtml() -> body: string
        |  @content-type text/html
        |  @path web/static
        |
        |  Produce a small page.
        |
        |flow Main() -> body: string
        |  body = indexHtml()
        |""".stripMargin
    )
    assertEquals(p.blocks.find(_.name == "indexHtml").map(_.kind), Some(BlockKind.Asset(AssetContentType.Html, "web/static")))

  test("LLM asset block requires @content-type"):
    val report = expectFailure(Parser.parseProgramDef(
      """asset noType() -> body: string
        |
        |  Some prompt.
        |
        |flow Main() -> body: string
        |  body = noType()
        |""".stripMargin
    ))
    assert(report.diagnostics.exists(_.message.contains("missing required '@content-type'")), render(report))

  test("LLM asset block rejects unsupported content-type"):
    val report = expectFailure(Parser.parseProgramDef(
      """asset png() -> body: string
        |  @content-type image/png
        |
        |  Some prompt.
        |
        |flow Main() -> body: string
        |  body = png()
        |""".stripMargin
    ))
    assert(report.diagnostics.exists(_.message.contains("unsupported content type 'image/png'")), render(report))

  test("LLM asset block rejects @path with .. segments"):
    val report = expectFailure(Parser.parseProgramDef(
      """asset bad() -> body: string
        |  @content-type text/html
        |  @path ../secrets
        |
        |  Prompt.
        |
        |flow Main() -> body: string
        |  body = bad()
        |""".stripMargin
    ))
    assert(report.diagnostics.exists(_.message.contains("must not contain '..'")), render(report))

  test("LLM asset block rejects non-string output type"):
    val report = expectFailure(Parser.parseProgramDef(
      """asset bad() -> body: int
        |  @content-type text/html
        |
        |  Some prompt.
        |
        |flow Main() -> body: string
        |  body = "x"
        |""".stripMargin
    ))
    assert(report.diagnostics.exists(_.message.contains("must declare output type 'string'")), render(report))

  test("parses StaticAsset block with literal HTML"):
    val p = parse(
      """static asset appShell() -> body: string
        |  @content-type text/html
        |  @path web
        |
        |  <h1>Hand-written</h1>
        |
        |flow Main() -> body: string
        |  body = appShell()
        |""".stripMargin
    )
    val asset = p.blocks.find(_.name == "appShell").getOrElse(fail("appShell not parsed"))
    assertEquals(asset.kind, BlockKind.StaticAsset(AssetContentType.Html, "web", "<h1>Hand-written</h1>\n"))
    assertEquals(asset.inputs, Nil)
    assertEquals(asset.output, Port("body", FormosaType.String))

  test("StaticAsset accepts CSS and JavaScript"):
    val css = parse(
      """static asset stylesCss() -> body: string
        |  @content-type text/css
        |
        |  body { margin: 0; }
        |
        |flow Main() -> body: string
        |  body = stylesCss()
        |""".stripMargin
    )
    assertEquals(
      css.blocks.find(_.name == "stylesCss").map(_.kind),
      Some(BlockKind.StaticAsset(AssetContentType.Css, "", "body { margin: 0; }\n"))
    )

    val js = parse(
      """static asset bootJs() -> body: string
        |  @content-type text/javascript
        |
        |  console.log("hi");
        |
        |flow Main() -> body: string
        |  body = bootJs()
        |""".stripMargin
    )
    assertEquals(
      js.blocks.find(_.name == "bootJs").map(_.kind),
      Some(BlockKind.StaticAsset(AssetContentType.JavaScript, "", "console.log(\"hi\");\n"))
    )

  test("StaticAsset rejects non-empty parameter list in V1"):
    val report = expectFailure(Parser.parseProgramDef(
      """static asset bad(name: string) -> body: string
        |  @content-type text/html
        |
        |  <p>x</p>
        |
        |flow Main() -> body: string
        |  body = bad()
        |""".stripMargin
    ))
    assert(report.diagnostics.exists(_.message.contains("must declare an empty parameter list")), render(report))

  test("StaticAsset rejects unsupported content type"):
    val report = expectFailure(Parser.parseProgramDef(
      """static asset bad() -> body: string
        |  @content-type image/png
        |
        |  <p>x</p>
        |
        |flow Main() -> body: string
        |  body = bad()
        |""".stripMargin
    ))
    assert(report.diagnostics.exists(_.message.contains("unsupported content type 'image/png'")), render(report))

  test("parses json derive directives as generated callables with decode result struct"):
    val p = parse(
      """struct Flight
        |  @derives json as flightToJson, flightFromJson
        |  number: string
        |
        |flow Main() -> body: string
        |  flight = {"number": "FM101"}
        |  body = flightToJson(flight)
        |""".stripMargin
    )

    assertEquals(p.generatedCallables.map(_.name), List("flightToJson", "flightFromJson"))
    assert(p.structs.exists(_.name == "FlightJsonResult"))

  test("parses encode-only json derive directives without decode result struct"):
    val p = parse(
      """struct Flight
        |  @derives json as flightToJson
        |  number: string
        |
        |flow Main() -> body: string
        |  flight = {"number": "FM101"}
        |  body = flightToJson(flight)
        |""".stripMargin
    )

    assertEquals(p.generatedCallables.map(_.name), List("flightToJson"))
    assert(!p.structs.exists(_.name == "FlightJsonResult"))

  test("reports unsupported derive formats"):
    val report = expectFailure(
      Parser.parseProgramDef(
        """struct Flight
          |  @derives yaml as flightToYaml, flightFromYaml
          |  number: string
          |""".stripMargin
      )
    )

    assert(
      report.diagnostics.exists(_.message.contains("Unsupported derive format 'yaml'; supported formats: json")),
      render(report)
    )

  test("reports invalid derive syntax"):
    val report = expectFailure(
      Parser.parseProgramDef(
        """struct Flight
          |  @derives json flightToJson, flightFromJson
          |  number: string
          |""".stripMargin
      )
    )

    assert(report.diagnostics.exists(_.message.contains("Invalid derives directive")), render(report))

  test("reports json derive target and generated name conflicts"):
    val report = expectFailure(
      Parser.parseProgramDef(
        """struct encode
          |  @derives json as encode, encode
          |  value: string
          |""".stripMargin
      )
    )

    val rendered = render(report)
    assert(report.diagnostics.exists(_.message.contains("must be distinct")), rendered)
    assert(report.diagnostics.exists(_.message.contains("conflicts with an existing struct")), rendered)

  test("reports json derive result struct conflicts"):
    val report = expectFailure(
      Parser.parseProgramDef(
        """struct Flight
          |  @derives json as flightToJson, flightFromJson
          |  number: string
          |
          |struct FlightJsonResult
          |  ok: bool
          |""".stripMargin
      )
    )

    assert(report.diagnostics.exists(_.message.contains("FlightJsonResult")), render(report))

  test("does not reserve derive result struct name for encode-only directives"):
    val p = parse(
      """struct Flight
        |  @derives json as flightToJson
        |  number: string
        |
        |struct FlightJsonResult
        |  ok: bool
        |""".stripMargin
    )

    assertEquals(p.generatedCallables.map(_.name), List("flightToJson"))
    assertEquals(p.structs.count(_.name == "FlightJsonResult"), 1)

  test("reports derives directives outside structs"):
    val report = expectFailure(
      Parser.parseProgramDef(
        """@derives json as flightToJson, flightFromJson
          |
          |struct Flight
          |  number: string
          |""".stripMargin
      )
    )

    assert(report.diagnostics.exists(_.message.contains("may only appear inside a struct")), render(report))

  test("parseProgramDef aggregates multiple semantic diagnostics with source refs"):
    val report = expectFailure(
      Parser.parseProgramDef(
        """block badFirst(x: unit) -> MissingType
          |  Desc.
          |
          |block badSecond(value: MissingInput) -> int
          |  Desc.
          |""".stripMargin
      )
    )

    assert(report.diagnostics.size >= 3, render(report))
    assert(report.diagnostics.forall(_.domain == DiagnosticDomain.parsing), render(report))
    assertEquals(report.diagnostics.flatMap(_.source.map(_.line)).distinct.sorted, Vector(1, 4))

  test("parseProgramDef returns a single parsing diagnostic for malformed syntax"):
    val report = expectFailure(
      Parser.parseProgramDef(
        """flow Main() -> result: int
          |  result =
          |""".stripMargin
      )
    )

    assertEquals(report.diagnostics.size, 1)
    assertEquals(report.diagnostics.head.domain, DiagnosticDomain.parsing)
    assertEquals(report.diagnostics.head.source.map(_.line), Some(2))

  // ─── Type aliases ─────────────────────────────────────────────────────────

  test("passes through int unchanged"):
    val p = parse("block f(x: int) -> int\n\n  Desc.\n")
    assertEquals(p.blocks.head.inputs.head.tpe, FormosaType.Int32)
    assertEquals(p.blocks.head.output.tpe, FormosaType.Int32)

  test("passes through long unchanged"):
    val p = parse("block f(x: long) -> long\n\n  Desc.\n")
    assertEquals(p.blocks.head.inputs.head.tpe, FormosaType.Int64)
    assertEquals(p.blocks.head.output.tpe, FormosaType.Int64)

  test("passes through float unchanged"):
    val p = parse("block f(x: float) -> float\n\n  Desc.\n")
    assertEquals(p.blocks.head.inputs.head.tpe, FormosaType.Float32)
    assertEquals(p.blocks.head.output.tpe, FormosaType.Float32)

  test("passes through double unchanged"):
    val p = parse("block f(x: double) -> double\n\n  Desc.\n")
    assertEquals(p.blocks.head.inputs.head.tpe, FormosaType.Float64)
    assertEquals(p.blocks.head.output.tpe, FormosaType.Float64)

  test("passes through string type unchanged"):
    val p = parse("block f(x: string) -> string\n\n  Desc.\n")
    assertEquals(p.blocks.head.inputs.head.tpe, FormosaType.String)
    assertEquals(p.blocks.head.output.tpe, FormosaType.String)

  test("parses bytes in structs, builtins, and flows"):
    val p = parse(
      """struct ByteBox
        |  payload: bytes
        |
        |builtin wrap(payload: bytes) -> result: ByteBox
        |  @effects fs.read
        |  Wraps bytes.
        |
        |flow helper(payload: bytes) -> result: ByteBox
        |  @effects fs.read
        |  result = wrap(payload)
        |""".stripMargin
    )
    assertEquals(p.structs.head.fields.head.tpe, FormosaType.Bytes)
    assertEquals(p.builtins.head.inputs.head.tpe, FormosaType.Bytes)
    assertEquals(p.flows.head.inputs.head.tpe, FormosaType.Bytes)

  test("passes through bool type unchanged"):
    val p = parse("block f(x: bool) -> bool\n\n  Desc.\n")
    assertEquals(p.blocks.head.inputs.head.tpe, FormosaType.Bool)
    assertEquals(p.blocks.head.output.tpe, FormosaType.Bool)

  test("rejects bytes in block signatures"):
    val err = intercept[RuntimeException] {
      parse("block digest(payload: bytes) -> string\n  Reads bytes.\n")
    }
    assert(err.getMessage.contains("cannot use 'bytes'"))

  test("parses bool test comparisons"):
    val p = parse(
      """block isPos(n: int) -> bool
        |  Desc.
        |
        |  test positive
        |    expect isPos(1) == true
        |
        |  test negative
        |    expect isPos(-1) == false
        |""".stripMargin
    )
    val assertions = p.blocks.head.tests.map(_.statements.head.asInstanceOf[TestStmt.Expect].assertion)
    assertions match
      case List(
            TestAssertion.Compare(FlowExpr.Call(_, "isPos", List(FlowExpr.Literal(FlowLiteral.Int32(1)))), TestCompareOp.Eq, FlowExpr.Literal(FlowLiteral.Bool(true))),
            TestAssertion.Compare(FlowExpr.Call(_, "isPos", List(FlowExpr.Literal(FlowLiteral.Int32(-1)))), TestCompareOp.Eq, FlowExpr.Literal(FlowLiteral.Bool(false)))
          ) => ()
      case other =>
        fail(s"unexpected assertions: $other")

  test("bool input accepted in flow port"):
    val src =
      """block isEven(n: int) -> bool
        |  Returns true if n is even.
        |
        |  test even
        |    expect isEven(2) == true
        |
        |  test odd
        |    expect isEven(3) == false
        |
        |flow Main(n: int) -> result: bool
        |  result = isEven(n)
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.flows.head.output.tpe, FormosaType.Bool)

  test("parses string test comparisons"):
    val p = parse(
      """block greet(name: string) -> string
        |  Desc.
        |
        |  test world
        |    expect greet("world") == "hello"
        |""".stripMargin
    )
    val ex = p.blocks.head.tests.head.statements.head.asInstanceOf[TestStmt.Expect].assertion
    ex match
      case TestAssertion.Compare(FlowExpr.Call(_, "greet", List(FlowExpr.Literal(FlowLiteral.Str("world")))), TestCompareOp.Eq, FlowExpr.Literal(FlowLiteral.Str("hello"))) =>
        ()
      case other =>
        fail(s"unexpected assertion: $other")

  // ─── Block signature ────────────────────────────────────────────────────────

  test("parses block name"):
    val p = parse("block add(a: int, b: int) -> int\n\n  Desc.\n")
    assertEquals(p.blocks.head.name, "add")

  test("unnamed output port defaults to block name"):
    val p = parse("block add(a: int, b: int) -> int\n\n  Desc.\n")
    assertEquals(p.blocks.head.output.name, "add")

  test("explicit output port name is used when provided"):
    val p = parse("block add(a: int, b: int) -> sum: int\n\n  Desc.\n")
    assertEquals(p.blocks.head.output.name, "sum")
    assertEquals(p.blocks.head.output.tpe, FormosaType.Int32)

  test("parses multiple inputs"):
    val p = parse("block f(a: int, b: int, c: int) -> int\n\n  Desc.\n")
    assertEquals(p.blocks.head.inputs.map(_.name), List("a", "b", "c"))

  test("parses single input"):
    val p = parse("block fib(n: int) -> int\n\n  Desc.\n")
    assertEquals(p.blocks.head.inputs, List(Port("n", FormosaType.Int32)))

  // ─── Description ──────────────────────────────────────────────────────────

  test("captures single-line description"):
    val p = parse("block f(x: int) -> int\n\n  Returns the square.\n")
    assertEquals(p.blocks.head.description, "Returns the square.")

  test("captures multi-line description joined by space"):
    val p = parse("block f(x: int) -> int\n\n  First line.\n  Second line.\n")
    assertEquals(p.blocks.head.description, "First line. Second line.")

  test("captures multi-paragraph description"):
    val p = parse("block f(x: int) -> int\n\n  First para.\n\n  Second para.\n")
    assert(p.blocks.head.description.contains("First para."))
    assert(p.blocks.head.description.contains("Second para."))

  test("a block specified by tests alone has an empty description"):
    val p = parse("block f(x: int) -> int\n  test identity\n    expect f(1) == 1\n")
    assertEquals(p.blocks.head.description, "")

  test("parses scalar prompt interpolation in block description"):
    val p = parse("block f(name: string) -> string\n  Greets ${name}.\n")
    assertEquals(
      p.blocks.head.promptTemplate.parts,
      List(
        PromptPart.Text("Greets "),
        PromptPart.Interpolation(InterpPath("name")),
        PromptPart.Text(".")
      )
    )

  test("parses nested prompt interpolation paths"):
    val p =
      parse(
        """struct User
          |  name: string
          |
          |block greet(user: User, tags: [string: 2]) -> string
          |  Uses ${user.name} with ${tags[0]}.
          |""".stripMargin
      )
    assertEquals(
      p.blocks.head.promptTemplate.parts,
      List(
        PromptPart.Text("Uses "),
        PromptPart.Interpolation(InterpPath("user", List(InterpPathSegment.Field("name")))),
        PromptPart.Text(" with "),
        PromptPart.Interpolation(InterpPath("tags", List(InterpPathSegment.Index(0)))),
        PromptPart.Text(".")
      )
    )

  test("supports escaped prompt interpolation markers in description text"):
    val p = parse("block f(name: string) -> string\n  Writes \\${name} literally.\n")
    assertEquals(p.blocks.head.promptTemplate.parts, List(PromptPart.Text("Writes ${name} literally.")))

  test("rejects unknown prompt interpolation inputs"):
    intercept[RuntimeException](
      parse("block f(name: string) -> string\n  Greets ${missing}.\n")
    )

  test("rejects invalid prompt interpolation field access on scalar inputs"):
    intercept[RuntimeException](
      parse("block f(count: int) -> int\n  Uses ${count.value}.\n")
    )

  test("rejects out of bounds prompt interpolation array access"):
    intercept[RuntimeException](
      parse("block f(items: [int: 2]) -> int\n  Uses ${items[2]}.\n")
    )

  test("rejects malformed prompt interpolation syntax"):
    intercept[RuntimeException](
      parse("block f(name: string) -> string\n  Greets ${name.\n")
    )

  // ─── Tests ────────────────────────────────────────────────────────────────

  test("parses single-arg test comparison"):
    val p = parse(
      """block fib(n: int) -> int
        |  Desc.
        |
        |  test fib 4
        |    expect fib(4) == 3
        |""".stripMargin
    )
    val ex = p.blocks.head.tests.head.statements.head.asInstanceOf[TestStmt.Expect].assertion
    ex match
      case TestAssertion.Compare(FlowExpr.Call(_, "fib", List(FlowExpr.Literal(FlowLiteral.Int32(4)))), TestCompareOp.Eq, FlowExpr.Literal(FlowLiteral.Int32(3))) =>
        ()
      case other =>
        fail(s"unexpected assertion: $other")

  test("parses multi-arg test comparison"):
    val p = parse(
      """block add(a: int, b: int) -> int
        |  Desc.
        |
        |  test sum
        |    expect add(40, 2) == 42
        |""".stripMargin
    )
    val ex = p.blocks.head.tests.head.statements.head.asInstanceOf[TestStmt.Expect].assertion
    ex match
      case TestAssertion.Compare(
            FlowExpr.Call(_, "add", List(FlowExpr.Literal(FlowLiteral.Int32(40)), FlowExpr.Literal(FlowLiteral.Int32(2)))),
            TestCompareOp.Eq,
            FlowExpr.Literal(FlowLiteral.Int32(42))
          ) => ()
      case other =>
        fail(s"unexpected assertion: $other")

  test("collects multiple tests"):
    val p = parse(
      """block fib(n: int) -> int
        |
        |  Desc.
        |
        |  test zero
        |    expect fib(0) == 0
        |
        |  test one
        |    expect fib(1) == 1
        |
        |  test four
        |    expect fib(4) == 3
        |""".stripMargin
    )
    assertEquals(p.blocks.head.tests.length, 3)

  test("block with no tests parses to empty list"):
    val p = parse("block f(x: int) -> int\n\n  Desc.\n")
    assertEquals(p.blocks.head.tests, Nil)

  test("block tests may only call the enclosing block"):
    intercept[RuntimeException](
      parse(
        """block add(a: int, b: int) -> int
          |  Desc.
          |
          |  test invalid
          |    expect other(1, 2) == 3
          |""".stripMargin
      )
    )

  test("effectful flows cannot define tests"):
    intercept[RuntimeException](
      parse(
        """effect log(msg: string)
          |  @effects console.write
          |  Writes to stdout.
          |
          |flow Main() -> result: int
          |  @effects console.write
          |  result = do:
          |    _ = log("hi")
          |    yield 1
          |
          |  test invalid
          |    expect Main() == 1
          |""".stripMargin
      )
    )

  test("parses named tests"):
    val p = parse(
      """block add(a: int, b: int) -> int
        |  Desc.
        |
        |  test one
        |    expect add(1, 2) == 3
        |
        |  test two
        |    expect add(0, 0) == 0
        |""".stripMargin
    )
    assertEquals(p.blocks.head.tests.length, 2)

  test("skips blank lines between blocks"):
    val src =
      """block f(x: int) -> int
        |
        |  Desc.
        |
        |  - f(x=1) == 1
        |
        |block g(x: int) -> int
        |
        |  Desc.
        |
        |  - g(x=2) == 2
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.blocks.length, 2)

  test("two blocks in one file yields two BlockDefs"):
    val src =
      """block add(a: int, b: int) -> int
        |
        |  Returns the sum.
        |
        |  - add(a=40, b=2) == 42
        |
        |block timesTwo(x: int) -> int
        |
        |  Returns x times two.
        |
        |  - timesTwo(x=21) == 42
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.blocks.length, 2)

  // ─── Flow ─────────────────────────────────────────────────────────────────

  private def flowSrc(blocks: String, flowBody: String): String =
    s"""${blocks}block add(a: int, b: int) -> int
       |  Returns the sum.
       |  - add(a=1, b=2) == 3
       |$flowBody""".stripMargin

  test("parses flow name"):
    val src = flowSrc("", "flow Main(a: int, b: int) -> y: int\n  y = add(a, b)\n")
    assertEquals(parse(src).flows.head.name, "Main")

  test("parses flow inputs"):
    val src = flowSrc("", "flow Main(a: int, b: int) -> y: int\n  y = add(a, b)\n")
    val flow = parse(src).flows.head
    assertEquals(flow.inputs.map(_.name), List("a", "b"))

  test("parses flow single output port"):
    val src = flowSrc("", "flow Main(a: int, b: int) -> y: int\n  y = add(a, b)\n")
    assertEquals(parse(src).flows.head.output.name, "y")

  test("builds structured source-flow statements for flat flow syntax"):
    val src =
      flowSrc(
        """block timesTwo(x: int) -> int
          |  Doubles.
          |  - timesTwo(x=2) == 4
          |""".stripMargin,
        "flow Main(a: int, b: int) -> y: int\n  sum = add(a, b)\n  y = timesTwo(sum)\n"
      )

    val flow = parse(src).flows.head
    assertEquals(flow.name, "Main")
    assertEquals(flow.statements.length, 2)
    assertEquals(
      flow.statements(0),
      FlowStmt.Let(
        lang.FlowBinding(
          "sum",
          FlowExpr.Call(CallId("Main#1:add"), "add", List(FlowExpr.Var("a"), FlowExpr.Var("b")))
        )
      )
    )
    assertEquals(
      flow.statements(1),
      FlowStmt.Let(
        lang.FlowBinding(
          "y",
          FlowExpr.Call(CallId("Main#2:timesTwo"), "timesTwo", List(FlowExpr.Var("sum")))
        )
      )
    )

  test("repeated calls to same callee get distinct call-site ids in flows"):
    val src =
      flowSrc(
        "",
        "flow Main(a: int, b: int) -> y: int\n  x = add(a, b)\n  y = add(x, b)\n"
      )

    val calls = parse(src).flows.head.statements.collect {
      case FlowStmt.Let(lang.FlowBinding(_, call: FlowExpr.Call, _)) => call
    }

    assertEquals(calls.length, 2)
    assertEquals(calls.map(_.callee), List("add", "add"))
    assertEquals(calls.map(_.callId), List(CallId("Main#1:add"), CallId("Main#2:add")))

  test("parses literal arguments into source flow expressions"):
    val src =
      flowSrc(
        "",
        """flow Main() -> y: int
          |  y = add(40, 2)
          |""".stripMargin
      )

    val flow = parse(src).flows.head
    assertEquals(
      flow.statements.head,
      FlowStmt.Let(
        lang.FlowBinding(
          "y",
          FlowExpr.Call(
            CallId("Main#1:add"),
            "add",
            List(FlowExpr.Literal(FlowLiteral.Int32(40)), FlowExpr.Literal(FlowLiteral.Int32(2)))
          )
        )
      )
    )

  test("parses nested call expressions into source flow expressions"):
    val src =
      """block add(a: int, b: int) -> int
        |  Desc.
        |  - add(a=1, b=2) == 3
        |
        |block timesTwo(x: int) -> int
        |  Desc.
        |  - timesTwo(x=2) == 4
        |
        |flow Main(a: int) -> y: int
        |  y = add(timesTwo(a), 2)
        |""".stripMargin

    val flow = parse(src).flows.head
    assertEquals(
      flow.statements.head,
      FlowStmt.Let(
        lang.FlowBinding(
          "y",
          FlowExpr.Call(
            CallId("Main#1:add"),
            "add",
            List(
              FlowExpr.Call(CallId("Main#2:timesTwo"), "timesTwo", List(FlowExpr.Var("a"))),
              FlowExpr.Literal(FlowLiteral.Int32(2))
            )
          )
        )
      )
    )

  test("ordered normalization hoists nested calls into deterministic bindings"):
    val src =
      """block add(a: int, b: int) -> int
        |  Desc.
        |  - add(a=1, b=2) == 3
        |
        |block timesTwo(x: int) -> int
        |  Desc.
        |  - timesTwo(x=2) == 4
        |
        |flow Main(a: int) -> y: int
        |  y = add(timesTwo(a), 2)
        |""".stripMargin

    val ordered = parse(src).orderedFlows.head
    assertEquals(
      ordered.statements,
      List(
        OrderedStmt.Let(
          lang.OrderedBinding(
            "__anf1",
            OrderedValue.Call(CallId("Main#2:timesTwo"), "timesTwo", List(OrderedAtom.Var("a")))
          )
        ),
        OrderedStmt.Let(
          lang.OrderedBinding(
            "y",
            OrderedValue.Call(
              CallId("Main#1:add"),
              "add",
              List(OrderedAtom.Var("__anf1"), OrderedAtom.Literal(FlowLiteral.Int32(2)))
            )
          )
        )
      )
    )

  test("parses do regions into source flow expressions"):
    val src =
      """effect printLine(msg: string)
        |  @effects console.write
        |  Prints msg.
        |
        |flow Main() -> result: int
        |  result =
        |    do:
        |      _ = printLine("hello")
        |      yield 42
        |""".stripMargin

    val flow = parse(src).flows.head
    assertEquals(
      flow.statements.head,
      FlowStmt.Let(
        lang.FlowBinding(
          "result",
          FlowExpr.Do(
            lang.FlowRegion(
              List(
                FlowStmt.Discard(
                  FlowExpr.Call(
                    CallId("Main#1:printLine"),
                    "printLine",
                    List(FlowExpr.Literal(FlowLiteral.Str("hello")))
                  )
                )
              ),
              FlowExpr.Literal(FlowLiteral.Int32(42))
            )
          )
        )
      )
    )

  test("parses bare calls as discard statements"):
    val src =
      """effect printLine(msg: string)
        |  @effects console.write
        |  Prints msg.
        |
        |flow Main() -> unit
        |  printLine("hello")
        |""".stripMargin

    val flow = parse(src).flows.head
    assertEquals(
      flow.statements,
      List(
        FlowStmt.Discard(
          FlowExpr.Call(
            CallId("Main#1:printLine"),
            "printLine",
            List(FlowExpr.Literal(FlowLiteral.Str("hello")))
          )
        )
      )
    )

  test("parses bare calls as discard statements inside do regions"):
    val src =
      """effect printLine(msg: string)
        |  @effects console.write
        |  Prints msg.
        |
        |flow Main() -> result: int
        |  result =
        |    do:
        |      printLine("hello")
        |      yield 42
        |""".stripMargin

    val flow = parse(src).flows.head
    assertEquals(
      flow.statements.head,
      FlowStmt.Let(
        lang.FlowBinding(
          "result",
          FlowExpr.Do(
            lang.FlowRegion(
              List(
                FlowStmt.Discard(
                  FlowExpr.Call(
                    CallId("Main#1:printLine"),
                    "printLine",
                    List(FlowExpr.Literal(FlowLiteral.Str("hello")))
                  )
                )
              ),
              FlowExpr.Literal(FlowLiteral.Int32(42))
            )
          )
        )
      )
    )

  test("parses inline if expressions into source flow expressions"):
    val src =
      """flow Main(flag: bool) -> result: int
        |  result = if flag then 1 else 0
        |""".stripMargin

    val flow = parse(src).flows.head
    assertEquals(
      flow.statements.head,
      FlowStmt.Let(
        lang.FlowBinding(
          "result",
          FlowExpr.IfThenElse(
            FlowExpr.Var("flag"),
            FlowExpr.Literal(FlowLiteral.Int32(1)),
            FlowExpr.Literal(FlowLiteral.Int32(0))
          )
        )
      )
    )

  test("parses multiline match expressions into source flow expressions"):
    val src =
      """flow Main(method: string) -> result: int
        |  result =
        |    method match
        |      case "GET": 1
        |      case "POST": 2
        |      default: 3
        |""".stripMargin

    val flow = parse(src).flows.head
    assertEquals(
      flow.statements.head,
      FlowStmt.Let(
        lang.FlowBinding(
          "result",
          FlowExpr.Match(
            FlowExpr.Var("method"),
            List(
              MatchArm(FlowLiteral.Str("GET"), FlowExpr.Literal(FlowLiteral.Int32(1))),
              MatchArm(FlowLiteral.Str("POST"), FlowExpr.Literal(FlowLiteral.Int32(2)))
            ),
            Some(FlowExpr.Literal(FlowLiteral.Int32(3)))
          )
        )
      )
    )

  test("parses statement-form match and synthesizes implicit unit default"):
    val src =
      """flow Main(routeId: int) -> unit
        |  routeId match
        |    case 1: unit
        |""".stripMargin

    val flow = parse(src).flows.head
    assertEquals(
      flow.statements,
      List(
        FlowStmt.Discard(
          FlowExpr.Match(
            FlowExpr.Var("routeId"),
            List(MatchArm(FlowLiteral.Int32(1), FlowExpr.Literal(FlowLiteral.Unit))),
            Some(FlowExpr.Literal(FlowLiteral.Unit)),
            requireUnitResult = true
          )
        )
      )
    )

  test("parses boolean combinators with standard precedence into nested if expressions"):
    val src =
      """flow Main(a: bool, b: bool, c: bool) -> result: bool
        |  result = a and b or not c
        |""".stripMargin

    val flow = parse(src).flows.head
    assertEquals(
      flow.statements.head,
      FlowStmt.Let(
        lang.FlowBinding(
          "result",
          FlowExpr.IfThenElse(
            FlowExpr.IfThenElse(
              FlowExpr.Var("a"),
              FlowExpr.Var("b"),
              FlowExpr.Literal(FlowLiteral.Bool(false))
            ),
            FlowExpr.Literal(FlowLiteral.Bool(true)),
            FlowExpr.IfThenElse(
              FlowExpr.Var("c"),
              FlowExpr.Literal(FlowLiteral.Bool(false)),
              FlowExpr.Literal(FlowLiteral.Bool(true))
            )
          )
        )
      )
    )

  test("parses grouped boolean combinators in while sugar conditions"):
    val src =
      """block keepGoing(flag: bool) -> bool
        |  Returns flag unchanged.
        |  - keepGoing(flag=true) == true
        |
        |block bump(n: int) -> int
        |  Returns n plus one.
        |  - bump(n=0) == 1
        |
        |flow Main(a: bool, b: bool, c: bool) -> result: int
        |  var i = 0
        |  while (a and b) or (not c):
        |    i := bump(i)
        |  result = i
        |""".stripMargin

    val flow = parse(src).flows.head
    flow.statements match
      case List(FlowStmt.Let(lang.FlowBinding("result", FlowExpr.Do(region), _))) =>
        region.statements(1) match
          case FlowStmt.Repeat(_, cond, _) =>
            assertEquals(
              cond,
              FlowExpr.IfThenElse(
                FlowExpr.IfThenElse(
                  FlowExpr.Var("a"),
                  FlowExpr.Var("b"),
                  FlowExpr.Literal(FlowLiteral.Bool(false))
                ),
                FlowExpr.Literal(FlowLiteral.Bool(true)),
                FlowExpr.IfThenElse(
                  FlowExpr.Var("c"),
                  FlowExpr.Literal(FlowLiteral.Bool(false)),
                  FlowExpr.Literal(FlowLiteral.Bool(true))
                )
              )
            )
          case other =>
            fail(s"Expected a while statement, got $other")
      case other =>
        fail(s"Expected sugared flow to lower into a single do region, got $other")

  test("ordered normalization preserves if branches as ordered regions"):
    val src =
      """effect printLine(msg: string)
        |  @effects console.write
        |  Prints msg.
        |
        |flow Main(flag: bool) -> result: int
        |  result =
        |    if flag then
        |      do:
        |        _ = printLine("even")
        |        yield 1
        |    else
        |      do:
        |        _ = printLine("odd")
        |        yield 0
        |""".stripMargin

    val ordered = parse(src).orderedFlows.head
    assertEquals(
      ordered.statements,
      List(
        OrderedStmt.Let(
          lang.OrderedBinding(
            "result",
            OrderedValue.Condition(
              OrderedAtom.Var("flag"),
              OrderedRegion(
                List(
                  OrderedStmt.Discard(
                    OrderedValue.Call(
                      CallId("Main#1:printLine"),
                      "printLine",
                      List(OrderedAtom.Literal(FlowLiteral.Str("even")))
                    )
                  )
                ),
                OrderedValue.Atom(OrderedAtom.Literal(FlowLiteral.Int32(1)))
              ),
              OrderedRegion(
                List(
                  OrderedStmt.Discard(
                    OrderedValue.Call(
                      CallId("Main#2:printLine"),
                      "printLine",
                      List(OrderedAtom.Literal(FlowLiteral.Str("odd")))
                    )
                  )
                ),
                OrderedValue.Atom(OrderedAtom.Literal(FlowLiteral.Int32(0)))
              )
            )
          )
        )
      )
    )

  test("ordered normalization lowers match expressions to nested equality conditions"):
    val src =
      """flow Main(method: string) -> result: int
        |  result =
        |    method match
        |      case "GET": 1
        |      case "POST": 2
        |      default: 3
        |""".stripMargin

    val ordered = parse(src).orderedFlows.head
    assertEquals(
      ordered.statements,
      List(
        OrderedStmt.Let(
          lang.OrderedBinding(
            "result",
            OrderedValue.Condition(
              OrderedAtom.Equal(OrderedAtom.Var("method"), OrderedAtom.Literal(FlowLiteral.Str("GET"))),
              OrderedRegion(
                Nil,
                OrderedValue.Atom(OrderedAtom.Literal(FlowLiteral.Int32(1)))
              ),
              OrderedRegion(
                Nil,
                OrderedValue.Condition(
                  OrderedAtom.Equal(OrderedAtom.Var("method"), OrderedAtom.Literal(FlowLiteral.Str("POST"))),
                  OrderedRegion(
                    Nil,
                    OrderedValue.Atom(OrderedAtom.Literal(FlowLiteral.Int32(2)))
                  ),
                  OrderedRegion(
                    Nil,
                    OrderedValue.Atom(OrderedAtom.Literal(FlowLiteral.Int32(3)))
                  )
                )
              )
            )
          )
        )
      )
    )

  test("ordered normalization preserves boolean short-circuiting as nested conditions"):
    val src =
      """block left(flag: bool) -> bool
        |  Returns flag unchanged.
        |  - left(flag=true) == true
        |
        |block right(flag: bool) -> bool
        |  Returns flag unchanged.
        |  - right(flag=true) == true
        |
        |flow Main(flag: bool) -> result: bool
        |  result = left(flag) and right(flag)
        |""".stripMargin

    val ordered = parse(src).orderedFlows.head
    assertEquals(
      ordered.statements,
      List(
        OrderedStmt.Let(
          lang.OrderedBinding(
            "__anf1",
            OrderedValue.Call(CallId("Main#1:left"), "left", List(OrderedAtom.Var("flag")))
          )
        ),
        OrderedStmt.Let(
          lang.OrderedBinding(
            "result",
            OrderedValue.Condition(
              OrderedAtom.Var("__anf1"),
              OrderedRegion(
                Nil,
                OrderedValue.Call(CallId("Main#2:right"), "right", List(OrderedAtom.Var("flag")))
              ),
              OrderedRegion(
                Nil,
                OrderedValue.Atom(OrderedAtom.Literal(FlowLiteral.Bool(false)))
              )
            )
          )
        )
      )
    )

  test("ordered normalization preserves flows that use if expressions"):
    val src =
      """flow Main(flag: bool) -> result: int
        |  result = if flag then 1 else 0
        |""".stripMargin

    val program = parse(src)
    assertEquals(program.flows.length, 1)
    assertEquals(program.orderedFlows.length, 1)

  test("ordered normalization preserves flows that use match expressions"):
    val src =
      """flow Main(method: string) -> result: int
        |  result =
        |    method match
        |      case "GET": 1
        |      default: 0
        |""".stripMargin

    val program = parse(src)
    assertEquals(program.flows.length, 1)
    assertEquals(program.orderedFlows.length, 1)

  test("rejects value-producing match without default"):
    val src =
      """flow Main(method: string) -> result: int
        |  result =
        |    method match
        |      case "GET": 1
        |""".stripMargin

    val err = intercept[RuntimeException](parse(src))
    assert(err.getMessage.contains("Value-producing match expressions must define a default branch"))

  test("parses loop expressions into source flow expressions"):
    val src =
      """block add(a: int, b: int) -> int
        |  Desc.
        |  - add(a=1, b=2) == 3
        |
        |flow Main() -> result: int
        |  result =
        |    loop (i = 0, acc = 0):
        |      next = add(i, 1)
        |      if false then yield acc else recur(next, acc)
        |""".stripMargin

    val flow = parse(src).flows.head
    assertEquals(
      flow.statements.head,
      FlowStmt.Let(
        lang.FlowBinding(
          "result",
          FlowExpr.Loop(
            List(
              LoopBinding("i", FlowExpr.Literal(FlowLiteral.Int32(0))),
              LoopBinding("acc", FlowExpr.Literal(FlowLiteral.Int32(0)))
            ),
            LoopBody(
              List(
                FlowStmt.Let(
                  lang.FlowBinding(
                    "next",
                    FlowExpr.Call(
                      CallId("Main#1:add"),
                      "add",
                      List(FlowExpr.Var("i"), FlowExpr.Literal(FlowLiteral.Int32(1)))
                    )
                  )
                )
              ),
              FlowExpr.IfThenElse(
                FlowExpr.Literal(FlowLiteral.Bool(false)),
                FlowExpr.Yield(FlowExpr.Var("acc")),
                FlowExpr.Recur(List(FlowExpr.Var("next"), FlowExpr.Var("acc")))
              )
            )
          )
        )
      )
    )

  test("ordered normalization preserves loop-carried bindings and body control values"):
    val src =
      """block add(a: int, b: int) -> int
        |  Desc.
        |  - add(a=1, b=2) == 3
        |
        |block isDone(i: int) -> bool
        |  Desc.
        |  - isDone(i=0) == false
        |
        |flow Main() -> result: int
        |  result =
        |    loop (i = 0):
        |      if isDone(i) then
        |        yield i
        |      else
        |        recur(add(i, 1))
        |""".stripMargin

    val ordered = parse(src).orderedFlows.head
    assertEquals(
      ordered.statements,
      List(
        OrderedStmt.Let(
          lang.OrderedBinding(
            "result",
            OrderedValue.Loop(
              List(OrderedLoopBinding("i", OrderedAtom.Literal(FlowLiteral.Int32(0)))),
              OrderedRegion(
                List(
                  OrderedStmt.Let(
                    lang.OrderedBinding(
                      "__anf1",
                      OrderedValue.Call(CallId("Main#1:isDone"), "isDone", List(OrderedAtom.Var("i")))
                    )
                  )
                ),
                OrderedValue.Condition(
                  OrderedAtom.Var("__anf1"),
                  OrderedRegion(
                    Nil,
                    OrderedValue.Yield(OrderedValue.Atom(OrderedAtom.Var("i")))
                  ),
                  OrderedRegion(
                    List(
                      OrderedStmt.Let(
                        lang.OrderedBinding(
                          "__anf2",
                          OrderedValue.Call(
                            CallId("Main#2:add"),
                            "add",
                            List(OrderedAtom.Var("i"), OrderedAtom.Literal(FlowLiteral.Int32(1)))
                          )
                        )
                      )
                    ),
                    OrderedValue.Recur(List(OrderedAtom.Var("__anf2")))
                  )
                )
              )
            )
          )
        )
      )
    )

  test("while names the variables it updates"):
    val src =
      """block lt(a: int, b: int) -> bool
        |  Returns true if a is less than b.
        |  - lt(a=1, b=2) == true
        |
        |block add(a: int, b: int) -> int
        |  Returns sum.
        |  - add(a=1, b=2) == 3
        |
        |flow Main(n: int) -> result: int
        |  var i = 0
        |  var acc = 0
        |  while lt(i, n):
        |    acc := add(acc, i)
        |    i := add(i, 1)
        |  result = acc
        |""".stripMargin

    val flow = parse(src).flows.head
    flow.statements match
      case List(FlowStmt.Let(lang.FlowBinding("result", FlowExpr.Do(region), _))) =>
        region.statements(2) match
          case FlowStmt.Repeat(names, _, _) =>
            assertEquals(names, List("i", "acc"))
          case other =>
            fail(s"Expected a while statement, got $other")
      case other =>
        fail(s"Expected sugared flow to lower into a single do region, got $other")

  test("mutable reassignment requires a preceding var declaration"):
    val src =
      """block add(a: int, b: int) -> int
        |  Returns sum.
        |  - add(a=1, b=2) == 3
        |
        |flow Main(n: int) -> result: int
        |  i := add(n, 1)
        |  result = i
        |""".stripMargin
    intercept[RuntimeException](parse(src))

  test("mutable variables must use := for updates"):
    val src =
      """block add(a: int, b: int) -> int
        |  Returns sum.
        |  - add(a=1, b=2) == 3
        |
        |flow Main(n: int) -> result: int
        |  var i = 0
        |  i = add(i, n)
        |  result = i
        |""".stripMargin
    intercept[RuntimeException](parse(src))

  test("ordered normalization preserves flows that use loop expressions"):
    val src =
      """flow Main() -> result: int
        |  result =
        |    loop (i = 0):
        |      yield i
        |""".stripMargin

    val program = parse(src)
    assertEquals(program.flows.length, 1)
    assertEquals(program.orderedFlows.length, 1)

  test("loop validation allows nested do regions that terminate with recur control"):
    val src =
      """block add(a: int, b: int) -> int
        |  Desc.
        |  - add(a=1, b=2) == 3
        |
        |block isDone(i: int) -> bool
        |  Desc.
        |  - isDone(i=0) == false
        |
        |flow Main() -> result: int
        |  result =
        |    loop (i = 0):
        |      if isDone(i) then
        |        yield i
        |      else
        |        do:
        |          next = add(i, 1)
        |          recur(next)
        |""".stripMargin

    val program = parse(src)
    assertEquals(program.flows.length, 1)
    assertEquals(program.orderedFlows.length, 1)

  test("loop validation rejects recur arity mismatches"):
    val src =
      """flow Main() -> result: int
        |  result =
        |    loop (i = 0, acc = 0):
        |      recur(i)
        |""".stripMargin

    val err = intercept[RuntimeException](parse(src))
    assert(err.getMessage.contains("expects 2 argument(s)"))

  test("loop validation rejects bodies without yield or recur control"):
    val src =
      """flow Main() -> result: int
        |  result =
        |    loop (i = 0):
        |      i
        |""".stripMargin

    val err = intercept[RuntimeException](parse(src))
    assert(err.getMessage.contains("must terminate with yield/recur"))

  test("yield is rejected outside loops"):
    val src =
      """flow Main() -> result: int
        |  result = yield 1
        |""".stripMargin

    val err = intercept[RuntimeException](parse(src))
    assert(err.getMessage.contains("may only appear inside loop bodies"))

  test("recur is rejected outside loops"):
    val src =
      """flow Main() -> result: int
        |  result = recur(1)
        |""".stripMargin

    val err = intercept[RuntimeException](parse(src))
    assert(err.getMessage.contains("may only appear inside loop bodies"))

  test("ordered normalization inlines do region statements before the outer binding"):
    val src =
      """block add(a: int, b: int) -> int
        |  Desc.
        |  - add(a=1, b=2) == 3
        |
        |block timesTwo(x: int) -> int
        |  Desc.
        |  - timesTwo(x=2) == 4
        |
        |flow Main(a: int, b: int) -> result: int
        |  result =
        |    do:
        |      x = add(a, b)
        |      y = timesTwo(x)
        |      yield y
        |""".stripMargin

    val ordered = parse(src).orderedFlows.head
    assertEquals(
      ordered.statements,
      List(
        OrderedStmt.Let(
          lang.OrderedBinding(
            "x",
            OrderedValue.Call(CallId("Main#1:add"), "add", List(OrderedAtom.Var("a"), OrderedAtom.Var("b")))
          )
        ),
        OrderedStmt.Let(
          lang.OrderedBinding(
            "y",
            OrderedValue.Call(CallId("Main#2:timesTwo"), "timesTwo", List(OrderedAtom.Var("x")))
          )
        ),
        OrderedStmt.Let(
          lang.OrderedBinding(
            "result",
            OrderedValue.Atom(OrderedAtom.Var("y"))
          )
        )
      )
    )

  test("ordered normalization keeps do locals scoped by renaming collisions"):
    val src =
      """block add(a: int, b: int) -> int
        |  Desc.
        |  - add(a=1, b=2) == 3
        |
        |flow Main(value: int) -> result: int
        |  result =
        |    do:
        |      value = add(value, 1)
        |      yield value
        |""".stripMargin

    val ordered = parse(src).orderedFlows.head
    assertEquals(
      ordered.statements,
      List(
        OrderedStmt.Let(
          lang.OrderedBinding(
            "value__anf1",
            OrderedValue.Call(
              CallId("Main#1:add"),
              "add",
              List(OrderedAtom.Var("value"), OrderedAtom.Literal(FlowLiteral.Int32(1)))
            )
          )
        ),
        OrderedStmt.Let(
          lang.OrderedBinding(
            "result",
            OrderedValue.Atom(OrderedAtom.Var("value__anf1"))
          )
        )
      )
    )

  test("parses field access into source flow expressions"):
    val src =
      """struct Point
        |  x: int
        |  y: int
        |
        |flow Main(point: Point) -> value: int
        |  value = point.x
        |""".stripMargin

    val flow = parse(src).flows.head
    assertEquals(
      flow.statements.head,
      FlowStmt.Let(
        lang.FlowBinding(
          "value",
          FlowExpr.Field(FlowExpr.Var("point"), "x")
        )
      )
    )
    assertEquals(
      parse(src).orderedFlows.head.statements.head,
      OrderedStmt.Let(
        lang.OrderedBinding(
          "value",
          OrderedValue.Atom(OrderedAtom.Field(OrderedAtom.Var("point"), "x"))
        )
      )
    )

  test("parses struct literals into source flow expressions"):
    val src =
      """struct Point
        |  x: int
        |  y: int
        |
        |flow Main() -> value: Point
        |  value = { x = 0, y = 0 }
        |""".stripMargin

    val flow = parse(src).flows.head
    assertEquals(
      flow.statements.head,
      FlowStmt.Let(
        lang.FlowBinding(
          "value",
          FlowExpr.StructLiteral(
            List(
              "x" -> FlowExpr.Literal(FlowLiteral.Int32(0)),
              "y" -> FlowExpr.Literal(FlowLiteral.Int32(0))
            )
          )
        )
      )
    )
    assertEquals(
      parse(src).orderedFlows.head.statements.head,
      OrderedStmt.Let(
        lang.OrderedBinding(
          "value",
          OrderedValue.Atom(
            OrderedAtom.Struct(
              List(
                "x" -> OrderedAtom.Literal(FlowLiteral.Int32(0)),
                "y" -> OrderedAtom.Literal(FlowLiteral.Int32(0))
              ),
              FormosaType.Named("Point")
            )
          )
        )
      )
    )

  test("ordered normalization preserves struct literal call arguments"):
    val src =
      """struct Point
        |  x: int
        |  y: int
        |
        |block getX(point: Point) -> int
        |  Desc.
        |  - getX(point={"x":1,"y":2}) == 1
        |
        |flow Main() -> value: int
        |  value = getX({ x = 1, y = 2 })
        |""".stripMargin

    val ordered = parse(src).orderedFlows.head
    assertEquals(
      ordered.statements,
      List(
        OrderedStmt.Let(
          lang.OrderedBinding(
            "value",
            OrderedValue.Call(
              CallId("Main#1:getX"),
              "getX",
              List(
                OrderedAtom.Struct(
                  List(
                    "x" -> OrderedAtom.Literal(FlowLiteral.Int32(1)),
                    "y" -> OrderedAtom.Literal(FlowLiteral.Int32(2))
                  ),
                  FormosaType.Named("Point")
                )
              )
            )
          )
        )
      )
    )

  test("parses field access after nested call expressions into source flow expressions"):
    val src =
      """struct Point
        |  x: int
        |  y: int
        |
        |block makePoint(x: int, y: int) -> Point
        |  Desc.
        |  - makePoint(x=1, y=2) == {"x":1,"y":2}
        |
        |flow Main() -> value: int
        |  value = makePoint(1, 2).x
        |""".stripMargin

    val flow = parse(src).flows.head
    assertEquals(
      flow.statements.head,
      FlowStmt.Let(
        lang.FlowBinding(
          "value",
          FlowExpr.Field(
            FlowExpr.Call(
              CallId("Main#1:makePoint"),
              "makePoint",
              List(FlowExpr.Literal(FlowLiteral.Int32(1)), FlowExpr.Literal(FlowLiteral.Int32(2)))
            ),
            "x"
          )
        )
      )
    )
  test("ordered normalization hoists calls inside field access targets"):
    val src =
      """struct Point
        |  x: int
        |  y: int
        |
        |block makePoint(x: int, y: int) -> Point
        |  Desc.
        |  - makePoint(x=1, y=2) == {"x":1,"y":2}
        |
        |flow Main() -> value: int
        |  value = makePoint(1, 2).x
        |""".stripMargin

    val ordered = parse(src).orderedFlows.head
    assertEquals(
      ordered.statements,
      List(
        OrderedStmt.Let(
          lang.OrderedBinding(
            "__anf1",
            OrderedValue.Call(
              CallId("Main#1:makePoint"),
              "makePoint",
              List(OrderedAtom.Literal(FlowLiteral.Int32(1)), OrderedAtom.Literal(FlowLiteral.Int32(2)))
            )
          )
        ),
        OrderedStmt.Let(
          lang.OrderedBinding(
            "value",
            OrderedValue.Atom(OrderedAtom.Field(OrderedAtom.Var("__anf1"), "x"))
          )
        )
      )
    )

  test("parses fixed-size array types in ports and struct fields"):
    val src =
      """struct SnakeState
        |  segments: [int: 16]
        |
        |block head(state: SnakeState) -> result: int
        |  Returns the head segment.
        |  - head(state={"segments":[1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16]}) == 1
        |""".stripMargin

    val p = parse(src)
    assertEquals(p.structs.head.fields.head.tpe, FormosaType.Array(FormosaType.Int32, 16))
    assertEquals(p.blocks.head.inputs.head.tpe, FormosaType.Named("SnakeState"))

  test("parses array literals into source flow expressions"):
    val src =
      """flow Main() -> values: [int: 3]
        |  values = [1, 2, 3]
        |""".stripMargin

    val flow = parse(src).flows.head
    flow.statements.head match
      case FlowStmt.Let(lang.FlowBinding("values", FlowExpr.ArrayLiteral(items, None, _), _)) =>
        assertEquals(items, List(1, 2, 3).map(n => FlowExpr.Literal(FlowLiteral.Int32(n))))
      case other => fail(s"unexpected statement: $other")
    assertEquals(
      parse(src).orderedFlows.head.statements.head,
      OrderedStmt.Let(
        lang.OrderedBinding(
          "values",
          OrderedValue.Atom(
            OrderedAtom.Array(
              List(
                OrderedAtom.Literal(FlowLiteral.Int32(1)),
                OrderedAtom.Literal(FlowLiteral.Int32(2)),
                OrderedAtom.Literal(FlowLiteral.Int32(3))
              ),
              FormosaType.Array(FormosaType.Int32, 3)
            )
          )
        )
      )
    )

  test("parses array indexing into source flow expressions"):
    val src =
      """flow Main() -> value: int
        |  values = [10, 20, 30]
        |  value = values[1]
        |""".stripMargin

    val flow = parse(src).flows.head
    val source = flow.statements(1) match
      case FlowStmt.Let(lang.FlowBinding(_, index: FlowExpr.Index, _)) => index.source
      case other                                                    => fail(s"Expected an index, found $other")
    assert(source.isDefined)
    assertEquals(
      flow.statements(1),
      FlowStmt.Let(
        lang.FlowBinding(
          "value",
          FlowExpr.Index(
            FlowExpr.Var("values"),
            FlowExpr.Literal(FlowLiteral.Int32(1)),
            source
          )
        )
      )
    )

    val ordered = parse(src).orderedFlows.head
    assertEquals(
      ordered.statements(1),
      OrderedStmt.Let(
        lang.OrderedBinding(
          "value",
          OrderedValue.Atom(
            OrderedAtom.Index(
              OrderedAtom.Var("values"),
              OrderedAtom.Literal(FlowLiteral.Int32(1)),
              source
            )
          )
        )
      )
    )

  test("ordered normalization preserves positional args as ordered call arguments"):
    val src = flowSrc("", "flow Main(a: int, b: int) -> y: int\n  y = add(a, b)\n")
    assertEquals(
      parse(src).orderedFlows.head.statements.head,
      OrderedStmt.Let(
        lang.OrderedBinding(
          "y",
          OrderedValue.Call(CallId("Main#1:add"), "add", List(OrderedAtom.Var("a"), OrderedAtom.Var("b")))
        )
      )
    )

  test("ordered normalization preserves literal arguments in call positions"):
    val src =
      flowSrc(
        "",
        """flow Main() -> y: int
          |  y = add(40, 2)
          |""".stripMargin
      )

    assertEquals(
      parse(src).orderedFlows.head.statements.head,
      OrderedStmt.Let(
        lang.OrderedBinding(
          "y",
          OrderedValue.Call(
            CallId("Main#1:add"),
            "add",
            List(OrderedAtom.Literal(FlowLiteral.Int32(40)), OrderedAtom.Literal(FlowLiteral.Int32(2)))
          )
        )
      )
    )

  test("ordered normalization preserves sub-flow calls"):
    val src =
      """block add(a: int, b: int) -> int
        |  Desc.
        |  - add(a=1, b=2) == 3
        |
        |flow Double(x: int) -> y: int
        |  y = add(x, x)
        |
        |flow Main(a: int) -> r: int
        |  r = Double(a)
        |""".stripMargin
    val p    = parse(src)
    assertEquals(p.flows.length, 2)
    val main = p.orderedFlows.find(_.name == "Main").get
    assertEquals(
      main.statements.head,
      OrderedStmt.Let(
        lang.OrderedBinding(
          "r",
          OrderedValue.Call(CallId("Main#1:Double"), "Double", List(OrderedAtom.Var("a")))
        )
      )
    )

  test("rejects call to Main from another flow"):
    val src =
      """block add(a: int, b: int) -> int
        |  Desc.
        |  - add(a=1, b=2) == 3
        |
        |flow Main(a: int, b: int) -> y: int
        |  y = add(a, b)
        |
        |flow Bad(a: int, b: int) -> z: int
        |  z = Main(a, b)
        |""".stripMargin
    val report = expectFailure(Parser.parseProgramDef(src))
    assertEquals(report.diagnostics.size, 1)
    assert(report.diagnostics.head.message.contains("Flow 'Main' cannot be called from flow 'Bad'"), render(report))

  test("rejects unresolved calls during parsing"):
    val src =
      """block add(a: int, b: int) -> int
        |  Desc.
        |  - add(a=1, b=2) == 3
        |
        |flow Main(a: int, b: int) -> y: int
        |  y = NotDefined(a, b)
        |""".stripMargin
    val report = expectFailure(Parser.parseProgramDef(src))
    assertEquals(report.diagnostics.size, 1)
    assert(report.diagnostics.head.message.contains("Unknown block, builtin, generated callable, or flow 'NotDefined'"), render(report))

  test("desugars multi-step flow with intermediate variables"):
    val src =
      """block add(a: int, b: int) -> int
        |  Returns the sum.
        |  - add(a=1, b=2) == 3
        |
        |block timesTwo(x: int) -> int
        |  Doubles.
        |  - timesTwo(x=2) == 4
        |
        |flow Main(a: int, b: int) -> y: int
        |  sum = add(a, b)
        |  y   = timesTwo(sum)
        |""".stripMargin
    val ordered = parse(src).orderedFlows.head
    assertEquals(
      ordered.statements,
      List(
        OrderedStmt.Let(
          lang.OrderedBinding(
            "sum",
            OrderedValue.Call(CallId("Main#1:add"), "add", List(OrderedAtom.Var("a"), OrderedAtom.Var("b")))
          )
        ),
        OrderedStmt.Let(
          lang.OrderedBinding(
            "y",
            OrderedValue.Call(CallId("Main#2:timesTwo"), "timesTwo", List(OrderedAtom.Var("sum")))
          )
        )
      )
    )

  test("ordered normalization keeps repeated callee invocations distinct by call id"):
    val src =
      flowSrc(
        "",
        "flow Main(a: int, b: int) -> y: int\n  x = add(a, b)\n  y = add(x, b)\n"
      )

    val ordered = parse(src).orderedFlows.head
    val callIds = ordered.statements.collect {
      case OrderedStmt.Let(lang.OrderedBinding(_, OrderedValue.Call(callId, "add", _))) => callId
    }
    assertEquals(callIds, List(CallId("Main#1:add"), CallId("Main#2:add")))

  test("ordered normalization hoists nested calls into temporaries"):
    val src =
      """block add(a: int, b: int) -> int
        |  Desc.
        |  - add(a=1, b=2) == 3
        |
        |block timesTwo(x: int) -> int
        |  Desc.
        |  - timesTwo(x=2) == 4
        |
        |flow Main(a: int) -> y: int
        |  y = add(timesTwo(a), 2)
        |""".stripMargin

    val ordered = parse(src).orderedFlows.head
    assertEquals(
      ordered.statements,
      List(
        OrderedStmt.Let(
          lang.OrderedBinding(
            "__anf1",
            OrderedValue.Call(CallId("Main#2:timesTwo"), "timesTwo", List(OrderedAtom.Var("a")))
          )
        ),
        OrderedStmt.Let(
          lang.OrderedBinding(
            "y",
            OrderedValue.Call(
              CallId("Main#1:add"),
              "add",
              List(OrderedAtom.Var("__anf1"), OrderedAtom.Literal(FlowLiteral.Int32(2)))
            )
          )
        )
      )
    )

  // ─── Integration ──────────────────────────────────────────────────────────

  test("parses every example"):
    val paths = Files.walk(Paths.get("examples"))
    try
      paths.filter(_.toString.endsWith(".fz")).forEach { path =>
        Parser.parseProgramDef(path).left.foreach(error => fail(s"$path: $error"))
      }
    finally paths.close()

  test("parses imported runtime builtins and declared effects"):
    val main = Files.createTempDirectory("formosa-runtime-parser-").resolve("main.fz")
    Files.writeString(
      main,
      """@import std/runtime/time.fz
        |@import std/runtime/random.fz
        |
        |flow Main() -> result: int
        |  @effects random, time.sleep
        |  sleepMs(1)
        |  result = randomInt()
        |""".stripMargin
    )
    val p = unwrap(Parser.parseProgramDef(main))
    assertEquals(
      p.builtins.map(_.name).sorted,
      List("formatLocalTime", "nowMs", "nowUnixMs", "randomInt", "randomIntBetween", "sleepMs")
    )
    assertEquals(p.flows.head.declaredEffects, Some(Set("random", "time.sleep")))

  // ─── Struct declarations ───────────────────────────────────────────────────

  test("parses a struct declaration with two fields"):
    val p = parse(
      """|struct Point
         |  x: double
         |  y: double
         |""".stripMargin
    )
    assertEquals(p.structs, List(StructDef("Point", List(FieldDef("x", FormosaType.Float64), FieldDef("y", FormosaType.Float64)))))

  test("parses struct used as port type in a block"):
    val p = parse(
      """|struct Vec2
         |  x: float
         |  y: float
         |
         |block length(v: Vec2) -> float
         |  Returns the Euclidean length.
         |  - length(v={"x": 3.0, "y": 4.0}) == 5.0
         |""".stripMargin
    )
    assertEquals(p.structs.head.name, "Vec2")
    assertEquals(p.blocks.head.inputs.head.tpe, FormosaType.Named("Vec2"))

  test("parses nested struct (field type is another struct)"):
    val p = parse(
      """|struct Vec2
         |  x: double
         |  y: double
         |
         |struct Line
         |  start: Vec2
         |  end: Vec2
         |""".stripMargin
    )
    assertEquals(p.structs.length, 2)
    assertEquals(p.structs(1).name, "Line")
    assertEquals(p.structs(1).fields(0).tpe, FormosaType.Named("Vec2"))

  test("parses struct example with JSON object value"):
    val p = parse(
      """|struct Vec2
         |  x: double
         |  y: double
         |
         |block makeVec2(x: double, y: double) -> Vec2
         |  Constructs a Vec2.
         |
         |  test builds vec
         |    expect makeVec2(1.0, 2.0) == { x = 1.0, y = 2.0 }
         |""".stripMargin
    )
    val ex = p.blocks.head.tests.head.statements.head.asInstanceOf[TestStmt.Expect].assertion
    ex match
      case TestAssertion.Compare(_, TestCompareOp.Eq, FlowExpr.StructLiteral(fields)) =>
        assertEquals(fields(0)._2, FlowExpr.Literal(FlowLiteral.Float64(1.0)))
        assertEquals(fields(1)._2, FlowExpr.Literal(FlowLiteral.Float64(2.0)))
      case other =>
        fail(s"unexpected assertion: $other")

  test("parses struct example with JSON object as argument"):
    val p = parse(
      """|struct Vec2
         |  x: double
         |  y: double
         |
         |block addVec2(a: Vec2, b: Vec2) -> Vec2
         |  Returns sum.
         |
         |  test adds vectors
         |    expect addVec2({ x = 1.0, y = 2.0 }, { x = 3.0, y = 4.0 }) == { x = 4.0, y = 6.0 }
         |""".stripMargin
    )
    val ex = p.blocks.head.tests.head.statements.head.asInstanceOf[TestStmt.Expect].assertion
    ex match
      case TestAssertion.Compare(FlowExpr.Call(_, "addVec2", args), TestCompareOp.Eq, FlowExpr.StructLiteral(fields)) =>
        assertEquals(args.length, 2)
        assertEquals(fields.map(_._1), List("x", "y"))
      case other =>
        fail(s"unexpected assertion: $other")

  test("parses JSON-style struct literals in expect expressions"):
    val p = parse(
      """|struct SnakeState
         |  running: int
         |  segments: [int: 4]
         |
         |block head(state: SnakeState) -> result: int
         |  Returns the head segment.
         |
         |  test reads json-style state
         |    expect head({"running":1,"segments":[7,6,5,4]}) == 7
         |""".stripMargin
    )

    val ex = p.blocks.head.tests.head.statements.head.asInstanceOf[TestStmt.Expect].assertion
    ex match
      case TestAssertion.Compare(FlowExpr.Call(_, "head", List(FlowExpr.StructLiteral(fields))), TestCompareOp.Eq, rhs) =>
        assertEquals(fields.map(_._1), List("running", "segments"))
        assertEquals(fields.head._2, FlowExpr.Literal(FlowLiteral.Int32(1)))
        assertEquals(
          fields(1)._2,
          FlowExpr.ArrayLiteral(
            List(
              FlowExpr.Literal(FlowLiteral.Int32(7)),
              FlowExpr.Literal(FlowLiteral.Int32(6)),
              FlowExpr.Literal(FlowLiteral.Int32(5)),
              FlowExpr.Literal(FlowLiteral.Int32(4))
            )
          )
        )
        assertEquals(rhs, FlowExpr.Literal(FlowLiteral.Int32(7)))
      case other =>
        fail(s"unexpected assertion: $other")

  test("parses named call arguments inside expect expressions"):
    val p = parse(
      """|struct SnakeState
         |  running: int
         |  segments: [int: 4]
         |
         |block head(state: SnakeState, fallback: int) -> result: int
         |  Returns the head segment.
         |
         |  test reads named args
         |    expect head(state={"running":1,"segments":[7,6,5,4]}, fallback=0) == 7
         |""".stripMargin
    )

    val ex = p.blocks.head.tests.head.statements.head.asInstanceOf[TestStmt.Expect].assertion
    ex match
      case TestAssertion.Compare(FlowExpr.Call(_, "head", args), TestCompareOp.Eq, rhs) =>
        assertEquals(args.length, 2)
        assert(args.head.isInstanceOf[FlowExpr.StructLiteral])
        assertEquals(args(1), FlowExpr.Literal(FlowLiteral.Int32(0)))
        assertEquals(rhs, FlowExpr.Literal(FlowLiteral.Int32(7)))
      case other =>
        fail(s"unexpected assertion: $other")

  test("rejects unknown type in block port"):
    intercept[RuntimeException](
      parse("block f(v: Unknown) -> double\n  Desc.\n  - f(v=1.0) == 1.0\n")
    )

  // ─── Effect blocks ────────────────────────────────────────────────────────

  test("parses effect signature"):
    val p = parse("effect printLine(msg: string)\n  @effects console.write\n  Prints msg.\n")
    assertEquals(p.blocks.head.name, "printLine")
    assertEquals(p.blocks.head.inputs, List(Port("msg", FormosaType.String)))
    assertEquals(p.blocks.head.output, Port("_", FormosaType.Unit))

  test("effect block has empty tests list"):
    val p = parse("effect printLine(msg: string)\n  @effects console.write\n  Prints msg.\n")
    assertEquals(p.blocks.head.tests, Nil)

  test("effect block description is captured"):
    val p = parse("effect log(msg: string)\n  @effects console.write\n  Writes msg to stdout.\n")
    assertEquals(p.blocks.head.description, "Writes msg to stdout.")

  test("effect block bullet descriptions are captured as part of the spec"):
    val p =
      parse(
        """effect renderGame(state: int)
          |  @effects console.write
          |  Renders the game board.
          |  - Draw walls as `#`
          |  - Draw the head as `@`
          |""".stripMargin
      )
    assertEquals(p.blocks.head.description, "Renders the game board. - Draw walls as `#` - Draw the head as `@`")

  test("effect block with no inputs parses correctly"):
    val p = parse("effect printNewline()\n  @effects console.write\n  Prints a newline.\n")
    assertEquals(p.blocks.head.inputs, Nil)
    assertEquals(p.blocks.head.output.tpe, FormosaType.Unit)
    assertEquals(p.blocks.head.declaredEffects, Some(Set("console.write")))
    assertEquals(p.blocks.head.inferredEffects, Set("console.write"))

  test("effect block without @effects is rejected"):
    intercept[RuntimeException](
      parse("effect printLine(msg: string)\n  Prints msg.\n")
    )

  test("flow infers effects from effectful callees"):
    val src =
      """effect printLine(msg: string)
        |  @effects console.write
        |  Prints msg.
        |
        |flow Main(msg: string) -> unit
        |  _ = printLine(msg)
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.flows.head.inferredEffects, Set("console.write"))
    assertEquals(p.flows.head.effectiveEffects, Set("console.write"))

  test("flow declared effects must match inferred effects exactly"):
    val src =
      """effect printLine(msg: string)
        |  @effects console.write
        |  Prints msg.
        |
        |flow Main(msg: string) -> unit
        |  @effects console.write, terminal.raw
        |  _ = printLine(msg)
        |""".stripMargin
    intercept[RuntimeException](parse(src))

  test("flow declared effects reject missing inferred capability"):
    val src =
      """effect printLine(msg: string)
        |  @effects console.write
        |  Prints msg.
        |
        |flow Main(msg: string) -> unit
        |  @effects terminal.raw
        |  _ = printLine(msg)
        |""".stripMargin
    intercept[RuntimeException](parse(src))

  test("flow declared effects accept an exact match"):
    val src =
      """effect printLine(msg: string)
        |  @effects console.write
        |  Prints msg.
        |
        |flow Main(msg: string) -> unit
        |  @effects console.write
        |  _ = printLine(msg)
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.flows.head.inferredEffects, Set("console.write"))

  test("unit is a valid output type for flow"):
    val src =
      """effect printLine(msg: string)
        |  @effects console.write
        |  Prints msg.
        |
        |flow Main(msg: string) -> unit
        |  _ = printLine(msg)
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.flows.head.output.tpe, FormosaType.Unit)

  test("unit flow keeps only ordered effect statements"):
    val src =
      """effect printLine(msg: string)
        |  @effects console.write
        |  Prints msg.
        |
        |flow Main(msg: string) -> unit
        |  _ = printLine(msg)
        |""".stripMargin
    val ordered = parse(src).orderedFlows.head
    assertEquals(ordered.statements.length, 1)
    assert(ordered.statements.head.isInstanceOf[OrderedStmt.Discard])

  test("unit flow preserves flow input as an ordered call argument"):
    val src =
      """effect printLine(msg: string)
        |  @effects console.write
        |  Prints msg.
        |
        |flow Main(msg: string) -> unit
        |  _ = printLine(msg)
        |""".stripMargin
    assertEquals(
      parse(src).orderedFlows.head.statements.head,
      OrderedStmt.Discard(
        OrderedValue.Call(CallId("Main#1:printLine"), "printLine", List(OrderedAtom.Var("msg")))
      )
    )

  test("zero-input effect block preserves an empty ordered call argument list"):
    val src =
      """effect printNewline()
        |  @effects console.write
        |  Prints newline.
        |
        |flow Main() -> unit
        |  _ = printNewline()
        |""".stripMargin
    assertEquals(
      parse(src).orderedFlows.head.statements.head,
      OrderedStmt.Discard(OrderedValue.Call(CallId("Main#1:printNewline"), "printNewline", Nil))
    )

  test("effect callee result cannot be used as downstream input"):
    val src =
      """effect printLine(msg: string)
        |  @effects console.write
        |  Prints msg.
        |
        |block add(a: int, b: int) -> int
        |  Returns sum.
        |  - add(a=1, b=2) == 3
        |
        |flow Main(a: int, b: int) -> int
        |  _ = printLine("hello")
        |  r = add(_, _)
        |  r
        |""".stripMargin
    intercept[RuntimeException](parse(src))

  test("parses builtin signature and metadata, inferring runtime family from effects"):
    val src =
      """builtin sleepMs(ms: int) -> unit
        |  @effects time.sleep
        |  Sleeps for the requested number of milliseconds.
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.builtins.head.name, "sleepMs")
    assertEquals(p.builtins.head.inputs, List(Port("ms", FormosaType.Int32)))
    assertEquals(p.builtins.head.output.tpe, FormosaType.Unit)
    assertEquals(p.builtins.head.runtimeFamily, "time")
    assertEquals(p.builtins.head.declaredEffects, Set("time.sleep"))

  test("flow inference includes builtin effects"):
    val src =
      """builtin randomInt() -> result: int
        |  @effects random
        |  Returns a pseudo-random integer.
        |
        |flow Main() -> result: int
        |  result = randomInt()
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.flows.head.inferredEffects, Set("random"))

  test("unit is rejected as input type in block"):
    intercept[RuntimeException](
      parse("block f(x: unit) -> int\n  Desc.\n  - f(x=1) == 1\n")
    )

  test("effect block coexists with regular block"):
    val src =
      """effect log(msg: string)
        |  @effects console.write
        |  Logs msg.
        |
        |block add(a: int, b: int) -> int
        |  Returns sum.
        |  - add(a=1, b=2) == 3
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.blocks.length, 2)
    assertEquals(p.blocks.find(_.name == "log").get.output.tpe, FormosaType.Unit)
    assertEquals(p.blocks.find(_.name == "add").get.output.tpe, FormosaType.Int32)

  test("ordered normalization preserves source order for independent effect calls"):
    val src =
      """effect printLine(msg: string)
        |  @effects console.write
        |  Prints msg.
        |
        |effect printNewline()
        |  @effects console.write
        |  Prints newline.
        |
        |flow Main() -> unit
        |  _ = printLine("first")
        |  _ = printNewline()
        |  _ = printLine("second")
        |""".stripMargin

    val program = parse(src)
    val ordered = program.orderedFlows.head
    assertEquals(
      ordered.statements,
      List(
        OrderedStmt.Discard(
          OrderedValue.Call(CallId("Main#1:printLine"), "printLine", List(OrderedAtom.Literal(FlowLiteral.Str("first"))))
        ),
        OrderedStmt.Discard(
          OrderedValue.Call(CallId("Main#2:printNewline"), "printNewline", Nil)
        ),
        OrderedStmt.Discard(
          OrderedValue.Call(CallId("Main#3:printLine"), "printLine", List(OrderedAtom.Literal(FlowLiteral.Str("second"))))
        )
      )
    )

    val callIds = ordered.statements.collect {
      case OrderedStmt.Discard(OrderedValue.Call(callId, callee, _)) => callee -> callId
    }
    assertEquals(
      callIds,
      List(
        "printLine" -> CallId("Main#1:printLine"),
        "printNewline" -> CallId("Main#2:printNewline"),
        "printLine" -> CallId("Main#3:printLine")
      )
    )

  test("ordered normalization preserves source order for bare effect calls"):
    val src =
      """effect printLine(msg: string)
        |  @effects console.write
        |  Prints msg.
        |
        |effect printNewline()
        |  @effects console.write
        |  Prints newline.
        |
        |flow Main() -> unit
        |  printLine("first")
        |  printNewline()
        |  printLine("second")
        |""".stripMargin

    val ordered = parse(src).orderedFlows.head
    assertEquals(
      ordered.statements,
      List(
        OrderedStmt.Discard(
          OrderedValue.Call(CallId("Main#1:printLine"), "printLine", List(OrderedAtom.Literal(FlowLiteral.Str("first"))))
        ),
        OrderedStmt.Discard(
          OrderedValue.Call(CallId("Main#2:printNewline"), "printNewline", Nil)
        ),
        OrderedStmt.Discard(
          OrderedValue.Call(CallId("Main#3:printLine"), "printLine", List(OrderedAtom.Literal(FlowLiteral.Str("second"))))
        )
      )
    )

  test("ordered normalization hoists nested call arguments before effect calls deterministically"):
    val src =
      """block prefixName(name: string) -> string
        |  Adds a prefix.
        |  - prefixName(name="Ada") == "User: Ada"
        |
        |effect printLine(msg: string)
        |  @effects console.write
        |  Prints msg.
        |
        |flow Main(name: string) -> unit
        |  _ = printLine(prefixName(name))
        |  _ = printLine("done")
        |""".stripMargin

    val program = parse(src)
    val ordered = program.orderedFlows.head
    assertEquals(
      ordered.statements,
      List(
        OrderedStmt.Let(
          lang.OrderedBinding(
            "__anf1",
            OrderedValue.Call(CallId("Main#2:prefixName"), "prefixName", List(OrderedAtom.Var("name")))
          )
        ),
        OrderedStmt.Discard(
          OrderedValue.Call(CallId("Main#1:printLine"), "printLine", List(OrderedAtom.Var("__anf1")))
        ),
        OrderedStmt.Discard(
          OrderedValue.Call(CallId("Main#3:printLine"), "printLine", List(OrderedAtom.Literal(FlowLiteral.Str("done"))))
        )
      )
    )

    val callIds = ordered.statements.collect {
      case OrderedStmt.Let(lang.OrderedBinding(_, OrderedValue.Call(callId, callee, _))) => callee -> callId
      case OrderedStmt.Discard(OrderedValue.Call(callId, callee, _))                     => callee -> callId
    }
    assertEquals(
      callIds,
      List(
        "prefixName" -> CallId("Main#2:prefixName"),
        "printLine" -> CallId("Main#1:printLine"),
        "printLine" -> CallId("Main#3:printLine")
      )
    )

  test("a struct can use a struct that is declared later"):
    val program = parse("struct Line\n  start: Vec2\n\nstruct Vec2\n  x: double\n")
    assertEquals(program.structs.map(_.name), List("Line", "Vec2"))

  test("rejects a struct that contains itself"):
    val source = "struct A\n  bs: list<B>\n\nstruct B\n  a: [A: 2]\n"
    val error = intercept[RuntimeException](parse(source))
    assert(error.getMessage.contains("Struct 'A' contains itself: A -> B -> A"), error.getMessage)

  // ─── @import directive ────────────────────────────────────────────────────

  private def imports(src: String): List[String] = Parser.extractImportPaths(src)

  test("extractImportPaths extracts a single import path"):
    assertEquals(imports("@import lib/math.fz\n"), List("lib/math.fz"))

  test("extractImportPaths extracts multiple import paths in order"):
    assertEquals(imports("@import a.fz\n@import b/c.fz\n"), List("a.fz", "b/c.fz"))

  test("extractImportPaths tolerates blank lines between import directives"):
    assertEquals(imports("@import a.fz\n\n@import b.fz\n"), List("a.fz", "b.fz"))

  test("extractImportPaths returns empty list when no imports are present"):
    assertEquals(imports("block f(x: int) -> int\n  Desc.\n  - f(x=1) == 1\n"), Nil)

  test("extractImportPaths stops at the first non-import, non-blank line"):
    assertEquals(imports("@import a.fz\nblock block\n  @import b.fz\n"), List("a.fz"))

  test("parseProgramDef skips @import lines and still parses blocks"):
    val src =
      """|@import lib.fz
         |block f(x: int) -> int
         |  Doubles x.
         |  - f(x=2) == 4
         |""".stripMargin
    val pd = parse(src)
    assertEquals(pd.blocks.head.name, "f")

  test("multiline JSON-style structs and arrays lower like inline literals"):
    val header =
      """struct Data
        |  label: string
        |  items: [int: 2]
        |flow sample() -> out: Data
        |""".stripMargin
    val multiline = parse(header +
      """  out =
        |    {
        |      "label": "a \" } [",
        |      "items": [
        |        1,
        |        // second value
        |
        |        2
        |      ]
        |    }
        |""".stripMargin)
    val inline = parse(header + """  out = {"label": "a \" } [", "items": [1, 2]}""")
    assertEquals(multiline.orderedFlows.head.statements, inline.orderedFlows.head.statements)

  test("supports multiline literals in test bindings, call arguments and both sides of expect"):
    val p = parse(
      """struct Data
        |  items: [int: 2]
        |block items(data: Data) -> result: [int: 2]
        |  Returns the items.
        |  test values
        |    xs = [
        |      1,
        |      2
        |    ]
        |    expect items({
        |      items = xs
        |    }) == [
        |      1, 2
        |    ]
        |    expect xs[1] == 2
        |""".stripMargin
    )
    val statements = p.blocks.head.tests.head.statements
    assertEquals(statements.size, 3)
    assertEquals(statements(1).asInstanceOf[TestStmt.Expect].source, "expect items({ items = xs }) == [ 1, 2 ]")

  test("reports physical lines inside and after multiline literals"):
    val header = "flow sample() -> out: [int: 2]\n  out = [\n"
    def errorLine(body: String) =
      expectFailure(Parser.parseProgramDef(header + body)).diagnostics.head.source.map(_.line)
    assertEquals(errorLine("   1, 2\n  ]"), Some(3))
    assertEquals(errorLine("    1, 2\n  }"), Some(4))
    assertEquals(errorLine("    1, 2"), Some(2))
    assertEquals(errorLine("    1, 2\n  ]\n  bad ="), Some(5))
