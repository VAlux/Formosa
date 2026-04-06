import lang.{BlockDef, FieldDef, Parser, Port, StructDef}
import lang.{Endpoint, Flow, ProgramDef, Wire}

class ParserSuite extends munit.FunSuite:

  private def parse(src: String): ProgramDef = Parser.parseProgramDef(src)

  // ─── Type aliases ─────────────────────────────────────────────────────────

  test("passes through int unchanged"):
    val p = parse("### f(x: int) -> int\n\nDesc.\n\n- f(x=1) == 1\n")
    assertEquals(p.blocks.head.inputs.head.tpe, "int")
    assertEquals(p.blocks.head.output.tpe, "int")

  test("passes through long unchanged"):
    val p = parse("### f(x: long) -> long\n\nDesc.\n\n- f(x=1) == 1\n")
    assertEquals(p.blocks.head.inputs.head.tpe, "long")
    assertEquals(p.blocks.head.output.tpe, "long")

  test("passes through float unchanged"):
    val p = parse("### f(x: float) -> float\n\nDesc.\n\n- f(x=1) == 1\n")
    assertEquals(p.blocks.head.inputs.head.tpe, "float")
    assertEquals(p.blocks.head.output.tpe, "float")

  test("passes through double unchanged"):
    val p = parse("### f(x: double) -> double\n\nDesc.\n\n- f(x=1) == 1\n")
    assertEquals(p.blocks.head.inputs.head.tpe, "double")
    assertEquals(p.blocks.head.output.tpe, "double")

  test("passes through string type unchanged"):
    val p = parse("### f(x: string) -> string\n\nDesc.\n\n- f(x=\"hi\") == \"hi\"\n")
    assertEquals(p.blocks.head.inputs.head.tpe, "string")
    assertEquals(p.blocks.head.output.tpe, "string")

  test("passes through bool type unchanged"):
    val p = parse("### f(x: bool) -> bool\n\nDesc.\n\n- f(x=true) == true\n")
    assertEquals(p.blocks.head.inputs.head.tpe, "bool")
    assertEquals(p.blocks.head.output.tpe, "bool")

  test("parses bool example values as JSON booleans"):
    val p = parse("### isPos(n: int) -> bool\n\nDesc.\n\n- isPos(n=1) == true\n- isPos(n=-1) == false\n")
    assertEquals(p.blocks.head.examples(0).value, ujson.True)
    assertEquals(p.blocks.head.examples(1).value, ujson.False)

  test("bool input accepted in flow port"):
    val src =
      """### isEven(n: int) -> bool
        |Returns true if n is even.
        |- isEven(n=2) == true
        |- isEven(n=3) == false
        |
        |### Flow: Main(n: int) -> result: bool
        |result = isEven(n)
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.flows.head.output.tpe, "bool")

  test("parses string example values"):
    val p = parse("### greet(name: string) -> string\n\nDesc.\n\n- greet(name=\"world\") == \"hello\"\n")
    val ex = p.blocks.head.examples.head
    assertEquals(ex.args.value.head, ujson.Str("world"))
    assertEquals(ex.value, ujson.Str("hello"))

  // ─── Block heading ────────────────────────────────────────────────────────

  test("parses block name"):
    val p = parse("### add(a: int, b: int) -> int\n\nDesc.\n\n- add(a=1, b=2) == 3\n")
    assertEquals(p.blocks.head.name, "add")

  test("unnamed output port defaults to block name"):
    val p = parse("### add(a: int, b: int) -> int\n\nDesc.\n\n- add(a=1, b=2) == 3\n")
    assertEquals(p.blocks.head.output.name, "add")

  test("explicit output port name is used when provided"):
    val p = parse("### add(a: int, b: int) -> sum: int\n\nDesc.\n\n- add(a=1, b=2) == 3\n")
    assertEquals(p.blocks.head.output.name, "sum")
    assertEquals(p.blocks.head.output.tpe, "int")

  test("parses multiple inputs"):
    val p = parse("### f(a: int, b: int, c: int) -> int\n\nDesc.\n\n- f(a=1, b=2, c=3) == 6\n")
    assertEquals(p.blocks.head.inputs.map(_.name), List("a", "b", "c"))

  test("parses single input"):
    val p = parse("### fib(n: int) -> int\n\nDesc.\n\n- fib(n=4) == 3\n")
    assertEquals(p.blocks.head.inputs, List(Port("n", "int")))

  // ─── Description ──────────────────────────────────────────────────────────

  test("captures single-line description"):
    val p = parse("### f(x: int) -> int\n\nReturns the square.\n\n- f(x=2) == 4\n")
    assertEquals(p.blocks.head.description, "Returns the square.")

  test("captures multi-line description joined by space"):
    val p = parse("### f(x: int) -> int\n\nFirst line.\nSecond line.\n\n- f(x=1) == 1\n")
    assertEquals(p.blocks.head.description, "First line. Second line.")

  test("captures multi-paragraph description"):
    val p = parse("### f(x: int) -> int\n\nFirst para.\n\nSecond para.\n\n- f(x=1) == 1\n")
    assert(p.blocks.head.description.contains("First para."))
    assert(p.blocks.head.description.contains("Second para."))

  test("description is empty when omitted"):
    val p = parse("### f(x: int) -> int\n\n- f(x=1) == 1\n")
    assertEquals(p.blocks.head.description, "")

  // ─── Examples ─────────────────────────────────────────────────────────────

  test("parses single-arg example"):
    val p = parse("### fib(n: int) -> int\n\nDesc.\n\n- fib(n=4) == 3\n")
    val ex = p.blocks.head.examples.head
    assertEquals(ex.args.value.map(_.num.toInt).toList, List(4))
    assertEquals(ex.value.num.toInt, 3)

  test("parses multi-arg example"):
    val p = parse("### add(a: int, b: int) -> int\n\nDesc.\n\n- add(a=40, b=2) == 42\n")
    val ex = p.blocks.head.examples.head
    assertEquals(ex.args.value.map(_.num.toInt).toList, List(40, 2))
    assertEquals(ex.value.num.toInt, 42)

  test("collects multiple examples"):
    val p = parse(
      "### fib(n: int) -> int\n\nDesc.\n\n- fib(n=0) == 0\n- fib(n=1) == 1\n- fib(n=4) == 3\n"
    )
    assertEquals(p.blocks.head.examples.length, 3)

  test("block with no examples parses to empty list"):
    val p = parse("### f(x: int) -> int\n\nDesc.\n")
    assertEquals(p.blocks.head.examples, Nil)

  // ─── Tolerant parsing ────────────────────────────────────────────────────

  test("skips prose before first block"):
    val src =
      """This is a preamble that should be ignored.
        |
        |### add(a: int, b: int) -> int
        |
        |Returns the sum.
        |
        |- add(a=1, b=2) == 3
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.blocks.length, 1)
    assertEquals(p.blocks.head.name, "add")

  test("skips HR separator between blocks"):
    val src =
      """### f(x: int) -> int
        |
        |Doubles x.
        |
        |- f(x=2) == 4
        |
        |---
        |
        |### g(x: int) -> int
        |
        |Triples x.
        |
        |- g(x=2) == 6
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.blocks.length, 2)
    assertEquals(p.blocks.map(_.name), List("f", "g"))

  test("skips blank lines between blocks"):
    val src =
      """### f(x: int) -> int
        |
        |Desc.
        |
        |- f(x=1) == 1
        |
        |
        |
        |### g(x: int) -> int
        |
        |Desc.
        |
        |- g(x=2) == 2
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.blocks.length, 2)

  test("two blocks in one file yields two BlockDefs"):
    val src =
      """### add(a: int, b: int) -> int
        |
        |Returns the sum.
        |
        |- add(a=40, b=2) == 42
        |
        |---
        |
        |### timesTwo(x: int) -> int
        |
        |Returns x times two.
        |
        |- timesTwo(x=21) == 42
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.blocks.length, 2)

  // ─── Flow ─────────────────────────────────────────────────────────────────

  private def flowSrc(blocks: String, flowBody: String): String =
    s"""${blocks}### add(a: int, b: int) -> int
       |Returns the sum.
       |- add(a=1, b=2) == 3
       |$flowBody""".stripMargin

  test("parses flow heading name"):
    val src = flowSrc("", "### Flow: Main(a: int, b: int) -> y: int\ny = add(a, b)\n")
    assertEquals(parse(src).flows.head.name, "Main")

  test("parses flow inputs"):
    val src = flowSrc("", "### Flow: Main(a: int, b: int) -> y: int\ny = add(a, b)\n")
    val flow = parse(src).flows.head
    assertEquals(flow.inputs.map(_.name), List("a", "b"))

  test("parses flow single output port"):
    val src = flowSrc("", "### Flow: Main(a: int, b: int) -> y: int\ny = add(a, b)\n")
    assertEquals(parse(src).flows.head.output.name, "y")

  test("desugars positional args to named-port wires"):
    val src = flowSrc("", "### Flow: Main(a: int, b: int) -> y: int\ny = add(a, b)\n")
    val wires = parse(src).flows.head.wires
    assertEquals(wires(0), Wire(Endpoint.In("a"), Endpoint.Block("add", "a")))
    assertEquals(wires(1), Wire(Endpoint.In("b"), Endpoint.Block("add", "b")))
    assertEquals(wires(2), Wire(Endpoint.Block("add", "add"), Endpoint.Out("y")))

  test("desugar resolves sub-flow call to Endpoint.Block wires"):
    val src =
      """### add(a: int, b: int) -> int
        |Desc.
        |- add(a=1, b=2) == 3
        |
        |### Flow: Double(x: int) -> y: int
        |y = add(x, x)
        |
        |### Flow: Main(a: int) -> r: int
        |r = Double(a)
        |""".stripMargin
    val p    = parse(src)
    assertEquals(p.flows.length, 2)
    val main = p.flows.find(_.name == "Main").get
    assertEquals(main.wires(0), Wire(Endpoint.In("a"), Endpoint.Block("Double", "x")))
    assertEquals(main.wires(1), Wire(Endpoint.Block("Double", "y"), Endpoint.Out("r")))

  test("desugar rejects call to Main from another flow"):
    val src =
      """### add(a: int, b: int) -> int
        |Desc.
        |- add(a=1, b=2) == 3
        |
        |### Flow: Main(a: int, b: int) -> y: int
        |y = add(a, b)
        |
        |### Flow: Bad(a: int, b: int) -> z: int
        |z = Main(a, b)
        |""".stripMargin
    intercept[RuntimeException](parse(src))

  test("desugar rejects forward reference to undefined flow"):
    val src =
      """### add(a: int, b: int) -> int
        |Desc.
        |- add(a=1, b=2) == 3
        |
        |### Flow: Main(a: int, b: int) -> y: int
        |y = NotDefined(a, b)
        |""".stripMargin
    intercept[RuntimeException](parse(src))

  test("desugars multi-step flow with intermediate variables"):
    val src =
      """### add(a: int, b: int) -> int
        |Returns the sum.
        |- add(a=1, b=2) == 3
        |
        |### timesTwo(x: int) -> int
        |Doubles.
        |- timesTwo(x=2) == 4
        |
        |### Flow: Main(a: int, b: int) -> y: int
        |sum = add(a, b)
        |y   = timesTwo(sum)
        |""".stripMargin
    val wires = parse(src).flows.head.wires
    assertEquals(wires(0), Wire(Endpoint.In("a"),              Endpoint.Block("add", "a")))
    assertEquals(wires(1), Wire(Endpoint.In("b"),              Endpoint.Block("add", "b")))
    assertEquals(wires(2), Wire(Endpoint.Block("add", "add"),  Endpoint.Block("timesTwo", "x")))
    assertEquals(wires(3), Wire(Endpoint.Block("timesTwo", "timesTwo"), Endpoint.Out("y")))

  // ─── Integration ──────────────────────────────────────────────────────────

  test("parses add.md correctly"):
    val src =
      """### add(a: int, b: int) -> int
        |
        |Returns the sum of the two integers.
        |
        |- add(a=40, b=2) == 42
        |- add(a=0, b=0) == 0
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.blocks.length, 1)
    val b = p.blocks.head
    assertEquals(b.name, "add")
    assertEquals(b.inputs, List(Port("a", "int"), Port("b", "int")))
    assertEquals(b.output, Port("add", "int"))
    assertEquals(b.examples.length, 2)

  test("parses flow.md to 2 blocks and 1 flow"):
    val src =
      """### add(a: int, b: int) -> int
        |
        |Returns the sum of the two integers.
        |
        |- add(a=40, b=2) == 42
        |
        |---
        |
        |### timesTwo(x: int) -> int
        |
        |Returns the input integer multiplied by 2.
        |
        |- timesTwo(x=21) == 42
        |
        |---
        |
        |### Flow: Main(a: int, b: int) -> y: int
        |sum = add(a, b)
        |y   = timesTwo(sum)
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.blocks.length, 2)
    assertEquals(p.flows.length, 1)
    assertEquals(p.flows.head.wires.length, 4)

  // ─── Struct declarations ───────────────────────────────────────────────────

  test("parses a struct declaration with two fields"):
    val p = parse(
      """|## Struct: Point
         |- x: double
         |- y: double
         |
         |""".stripMargin
    )
    assertEquals(p.structs, List(StructDef("Point", List(FieldDef("x", "double"), FieldDef("y", "double")))))

  test("parses struct used as port type in a block"):
    val p = parse(
      """|## Struct: Vec2
         |- x: float
         |- y: float
         |
         |### length(v: Vec2) -> float
         |Returns the Euclidean length.
         |- length(v={"x": 3.0, "y": 4.0}) == 5.0
         |""".stripMargin
    )
    assertEquals(p.structs.head.name, "Vec2")
    assertEquals(p.blocks.head.inputs.head.tpe, "Vec2")

  test("parses nested struct (field type is another struct)"):
    val p = parse(
      """|## Struct: Vec2
         |- x: double
         |- y: double
         |
         |## Struct: Line
         |- start: Vec2
         |- end: Vec2
         |
         |""".stripMargin
    )
    assertEquals(p.structs.length, 2)
    assertEquals(p.structs(1).name, "Line")
    assertEquals(p.structs(1).fields(0).tpe, "Vec2")

  test("parses struct example with JSON object value"):
    val p = parse(
      """|## Struct: Vec2
         |- x: double
         |- y: double
         |
         |### makeVec2(x: double, y: double) -> Vec2
         |Constructs a Vec2.
         |- makeVec2(x=1.0, y=2.0) == {"x": 1.0, "y": 2.0}
         |""".stripMargin
    )
    val ex = p.blocks.head.examples.head
    assertEquals(ex.value("x").num, 1.0)
    assertEquals(ex.value("y").num, 2.0)

  test("parses struct example with JSON object as argument"):
    val p = parse(
      """|## Struct: Vec2
         |- x: double
         |- y: double
         |
         |### addVec2(a: Vec2, b: Vec2) -> Vec2
         |Returns sum.
         |- addVec2(a={"x": 1.0, "y": 2.0}, b={"x": 3.0, "y": 4.0}) == {"x": 4.0, "y": 6.0}
         |""".stripMargin
    )
    val ex = p.blocks.head.examples.head
    assertEquals(ex.args.value(0)("x").num, 1.0)
    assertEquals(ex.args.value(1)("y").num, 4.0)
    assertEquals(ex.value("x").num, 4.0)

  test("rejects unknown type in block port"):
    intercept[RuntimeException](
      parse("### f(v: Unknown) -> double\nDesc.\n- f(v=1.0) == 1.0\n")
    )

  // ─── Effect blocks ────────────────────────────────────────────────────────

  test("parses effect block heading"):
    val p = parse("### Effect: printLine(msg: string)\nPrints msg.\n")
    assertEquals(p.blocks.head.name, "printLine")
    assertEquals(p.blocks.head.inputs, List(Port("msg", "string")))
    assertEquals(p.blocks.head.output, Port("_", "unit"))

  test("effect block has empty examples list"):
    val p = parse("### Effect: printLine(msg: string)\nPrints msg.\n")
    assertEquals(p.blocks.head.examples, Nil)

  test("effect block description is captured"):
    val p = parse("### Effect: log(msg: string)\nWrites msg to stdout.\n")
    assertEquals(p.blocks.head.description, "Writes msg to stdout.")

  test("effect block with no inputs parses correctly"):
    val p = parse("### Effect: printNewline()\nPrints a newline.\n")
    assertEquals(p.blocks.head.inputs, Nil)
    assertEquals(p.blocks.head.output.tpe, "unit")

  test("unit is a valid output type for flow"):
    val src =
      """### Effect: printLine(msg: string)
        |Prints msg.
        |
        |### Flow: Main(msg: string) -> unit
        |- _ = printLine(msg)
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.flows.head.output.tpe, "unit")

  test("unit flow produces no OUT wire"):
    val src =
      """### Effect: printLine(msg: string)
        |Prints msg.
        |
        |### Flow: Main(msg: string) -> unit
        |- _ = printLine(msg)
        |""".stripMargin
    val p = parse(src)
    val flow = p.flows.head
    assert(!flow.wires.exists { case Wire(_, Endpoint.Out(_)) => true; case _ => false })

  test("unit flow wires flow input to effect block input"):
    val src =
      """### Effect: printLine(msg: string)
        |Prints msg.
        |
        |### Flow: Main(msg: string) -> unit
        |- _ = printLine(msg)
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.flows.head.wires.head, Wire(Endpoint.In("msg"), Endpoint.Block("printLine", "msg")))

  test("zero-input effect block adds sentinel wire"):
    val src =
      """### Effect: printNewline()
        |Prints newline.
        |
        |### Flow: Main() -> unit
        |- _ = printNewline()
        |""".stripMargin
    val p = parse(src)
    assert(p.flows.head.wires.exists {
      case Wire(Endpoint.In("_"), Endpoint.Block("printNewline", "_")) => true
      case _ => false
    })

  test("effect callee result cannot be used as downstream input"):
    val src =
      """### Effect: printLine(msg: string)
        |Prints msg.
        |
        |### add(a: int, b: int) -> int
        |Returns sum.
        |- add(a=1, b=2) == 3
        |
        |### Flow: Main(a: int, b: int) -> int
        |- _ = printLine("hello")
        |- r = add(_, _)
        |- r
        |""".stripMargin
    intercept[RuntimeException](parse(src))

  test("unit is rejected as input type in block"):
    intercept[RuntimeException](
      parse("### f(x: unit) -> int\nDesc.\n- f(x=1) == 1\n")
    )

  test("effect block coexists with regular block"):
    val src =
      """### Effect: log(msg: string)
        |Logs msg.
        |
        |### add(a: int, b: int) -> int
        |Returns sum.
        |- add(a=1, b=2) == 3
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.blocks.length, 2)
    assertEquals(p.blocks.find(_.name == "log").get.output.tpe, "unit")
    assertEquals(p.blocks.find(_.name == "add").get.output.tpe, "int")

  test("rejects forward reference in struct fields"):
    intercept[RuntimeException](
      parse(
        """|## Struct: Line
           |- start: Vec2
           |- end: Vec2
           |
           |## Struct: Vec2
           |- x: double
           |- y: double
           |""".stripMargin
      )
    )

  // ─── @import directive ────────────────────────────────────────────────────

  private def imports(src: String): List[String] = Parser.extractImportPaths(src)

  test("extractImportPaths extracts a single import path"):
    assertEquals(imports("@import lib/math.md\n"), List("lib/math.md"))

  test("extractImportPaths extracts multiple import paths in order"):
    assertEquals(imports("@import a.md\n@import b/c.md\n"), List("a.md", "b/c.md"))

  test("extractImportPaths tolerates blank lines between import directives"):
    assertEquals(imports("@import a.md\n\n@import b.md\n"), List("a.md", "b.md"))

  test("extractImportPaths returns empty list when no imports are present"):
    assertEquals(imports("### f(x: int) -> int\nDesc.\n- f(x=1) == 1\n"), Nil)

  test("extractImportPaths stops at the first non-import, non-blank line"):
    assertEquals(imports("@import a.md\n### block\n@import b.md\n"), List("a.md"))

  test("parseProgramDef skips @import lines and still parses blocks"):
    val src =
      """|@import lib.md
         |### f(x: int) -> int
         |Doubles x.
         |- f(x=2) == 4
         |""".stripMargin
    val pd = parse(src)
    assertEquals(pd.blocks.head.name, "f")
