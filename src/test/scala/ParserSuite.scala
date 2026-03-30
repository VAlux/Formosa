import lang.{BlockDef, Parser, Port}
import lang.{Endpoint, Flow, ProgramDef, Wire}

class ParserSuite extends munit.FunSuite:

  private def parse(src: String): ProgramDef = Parser.parseProgramDef(src)

  // ─── Type aliases ─────────────────────────────────────────────────────────

  test("normalizes int to i32"):
    val p = parse("### f(x: int) -> int\n\nDesc.\n\n- f(x=1) == 1\n")
    assertEquals(p.blocks.head.inputs.head.tpe, "i32")
    assertEquals(p.blocks.head.output.tpe, "i32")

  test("normalizes long to i64"):
    val p = parse("### f(x: long) -> long\n\nDesc.\n\n- f(x=1) == 1\n")
    assertEquals(p.blocks.head.inputs.head.tpe, "i64")
    assertEquals(p.blocks.head.output.tpe, "i64")

  test("normalizes float to f32"):
    val p = parse("### f(x: float) -> float\n\nDesc.\n\n- f(x=1) == 1\n")
    assertEquals(p.blocks.head.inputs.head.tpe, "f32")
    assertEquals(p.blocks.head.output.tpe, "f32")

  test("normalizes double to f64"):
    val p = parse("### f(x: double) -> double\n\nDesc.\n\n- f(x=1) == 1\n")
    assertEquals(p.blocks.head.inputs.head.tpe, "f64")
    assertEquals(p.blocks.head.output.tpe, "f64")

  test("passes through raw WASM types unchanged"):
    val p = parse("### f(x: i32) -> i64\n\nDesc.\n\n- f(x=1) == 1\n")
    assertEquals(p.blocks.head.inputs.head.tpe, "i32")
    assertEquals(p.blocks.head.output.tpe, "i64")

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
    assertEquals(p.blocks.head.output.tpe, "i32")

  test("parses multiple inputs"):
    val p = parse("### f(a: int, b: int, c: int) -> int\n\nDesc.\n\n- f(a=1, b=2, c=3) == 6\n")
    assertEquals(p.blocks.head.inputs.map(_.name), List("a", "b", "c"))

  test("parses single input"):
    val p = parse("### fib(n: int) -> int\n\nDesc.\n\n- fib(n=4) == 3\n")
    assertEquals(p.blocks.head.inputs, List(Port("n", "i32")))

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

  test("parses flow heading name"):
    val src = "### Flow: Main(a: int) -> (y: int)\n- IN.a -> f.a\n- f.f -> OUT.y\n"
    val p = parse(src)
    assertEquals(p.flows.head.name, "Main")

  test("parses flow inputs and outputs"):
    val src = "### Flow: Main(a: int, b: int) -> (y: int)\n- IN.a -> f.a\n- IN.b -> f.b\n- f.f -> OUT.y\n"
    val p = parse(src)
    val flow = p.flows.head
    assertEquals(flow.inputs.map(_.name), List("a", "b"))
    assertEquals(flow.outputs.map(_.name), List("y"))

  test("parses wire lines"):
    val src = "### Flow: Main(a: int) -> (y: int)\n- IN.a -> add.a\n- add.add -> OUT.y\n"
    val p = parse(src)
    val wires = p.flows.head.wires
    assertEquals(wires(0), Wire(Endpoint.In("a"), Endpoint.Block("add", "a")))
    assertEquals(wires(1), Wire(Endpoint.Block("add", "add"), Endpoint.Out("y")))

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
    assertEquals(b.inputs, List(Port("a", "i32"), Port("b", "i32")))
    assertEquals(b.output, Port("add", "i32"))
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
        |### Flow: Main(a: int, b: int) -> (y: int)
        |- IN.a -> add.a
        |- IN.b -> add.b
        |- add.add -> timesTwo.x
        |- timesTwo.y -> OUT.y
        |""".stripMargin
    val p = parse(src)
    assertEquals(p.blocks.length, 2)
    assertEquals(p.flows.length, 1)
    assertEquals(p.flows.head.wires.length, 4)
