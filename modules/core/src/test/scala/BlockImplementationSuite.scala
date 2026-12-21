import lang.model.FormosaType.{Bool, Int32, Int64}
import lang.parser.Parser
import lang.verification.*
import testsupport.TestSupport.*

class BlockImplementationSuite extends munit.FunSuite:
  private val block = unwrap(
    Parser.parseProgramDef(
      """block pick(x: int, y: long, flag: bool) -> long
      |  @ensures result == y
      |  Return y.""".stripMargin
    )
  ).blocks.head

  test("types bindings in order and propagates width through nested choices"):
    val ir = unwrap(
      BlockImplementation.parse(
        block,
        """let a: int = x * 2 + 1
        |let b: bool = not (a <= x) or (flag implies a != 0)
        |let c: long = if b then -9223372036854775808 else if flag then y else 1
        |return if (if b then 0 else c) == y then c else y""".stripMargin
      )
    )
    assertEquals(ir.bindings.map(_._2.tpe), List(Int32, Bool, Int64))
    assertEquals(ir.result.tpe, Int64)
    val again = unwrap(BlockImplementation.parse(block, ir.canonical))
    assertEquals(again.bindings, ir.bindings)
    assertEquals(again.result, ir.result)

  test("rejects source, calls, side effects, invalid bindings, width and branch errors"):
    List(
      "",
      "func pick() int64 { return 0 }",
      "return y; panic()",
      "return pick(x, y, flag)",
      "return 2 / 1",
      "return x",
      "return y + x",
      "return flag",
      "return result",
      "return if x then y else y",
      "return if flag then y else true",
      "return 9223372036854775808",
      "let x: int = 1\nreturn y",
      "let result: long = y\nreturn y",
      "let n: long = n\nreturn n",
      "let n: long = m\nlet m: long = y\nreturn n",
      "let a: int = 2147483648\nreturn y",
      "let n: bool = true\nlet n: long = y\nreturn n",
      "return y\nreturn x",
      "return missing"
    ).foreach(text => assert(BlockImplementation.parse(block, text).isLeft, text))

  test("requires a pure scalar signature with a postcondition"):
    val unsupported = block.output.copy(tpe = lang.model.FormosaType.Float32)
    List(block.copy(isEffect = true), block.copy(contract = Contract()), block.copy(output = unsupported))
      .foreach(b => assert(BlockImplementation.parse(b, "return y").isLeft))

  test("IR conditional syntax remains separate from authored contracts"):
    assert(
      Parser
        .parseProgramDef(
          """block bad(x: int) -> int
        |  @ensures result == (if true then x else 0)
        |  Return x.""".stripMargin
        )
        .isLeft
    )
