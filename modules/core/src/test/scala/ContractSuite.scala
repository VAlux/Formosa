import lang.model.FormosaType.{Bool, Int64}
import lang.parser.Parser
import lang.verification.{Contract, Operator}
import lang.verification.Predicate.*
import testsupport.TestSupport.*
import versioning.cas.BlockDigests

import java.nio.file.Files

class ContractSuite extends munit.FunSuite:
  private def parse(text: String) = unwrap(Parser.parseProgramDef(text))

  test("preserves each clause separately from the prompt, tests and cache digest"):
    val source =
      """block copy(x: int) -> value: int
        |  @requires x >= 0
        |  @requires x < 100
        |  @ensures result == x
        |  @ensures result >= 0
        |
        |  Return x.
        |  test identity
        |    expect copy(2) == 2
        |""".stripMargin
    val block = parse(source).blocks.head
    val plain = parse(source.linesIterator.filterNot(_.contains("@")).mkString("\n")).blocks.head
    assertEquals(block.contract.requires.map(_.expression), List("x >= 0", "x < 100"))
    assertEquals(block.contract.ensures.map(_.source.line), List(4, 5))
    assertEquals(block.contract.ensures.head.source.column, Some(12))
    assertEquals(block.copy(contract = Contract()), plain)
    assertEquals(
      BlockDigests.defDigest(block, backend = DummyBackend),
      BlockDigests.defDigest(plain, backend = DummyBackend)
    )

  test("respects precedence, parentheses, right associative implication and contextual widths"):
    val flow = parse(
      """flow Main(x: long, a: bool, b: bool) -> value: long
        |  @requires not a or b and a implies b implies a
        |  @ensures (2 + 3) * 4 - -x == result
        |  @ensures result >= -9223372036854775808
        |  value = x""".stripMargin
    ).flows.head
    val a = Ref("a", Bool)
    val b = Ref("b", Bool)
    import Operator.*
    assertEquals(
      flow.contract.requires.head.predicate,
      Binary(Implies, Binary(Or, Not(a), Binary(And, b, a)), Binary(Implies, b, a))
    )
    val product = Binary(Mul, Binary(Add, Number(2, Int64), Number(3, Int64)), Number(4, Int64))
    assertEquals(
      flow.contract.ensures.head.predicate,
      Binary(Eq, Binary(Sub, product, Neg(Ref("x", Int64))), Ref("result", Int64))
    )
    assertEquals(flow.contract.ensures.last.predicate, Binary(Ge, Ref("result", Int64), Number(Long.MinValue, Int64)))

  test("resolves explicit return labels and result to the same value in block and flow postconditions"):
    val program = parse(
      """block identity(x: bool) -> allowed: bool
        |  @ensures x implies allowed
        |  @ensures allowed == result
        |  Return x.
        |
        |flow check(x: bool) -> allowed: bool
        |  @ensures x implies allowed
        |  @ensures allowed == result
        |  allowed = x""".stripMargin
    )
    import Operator.*
    val result = Ref("result", Bool)
    val expected = List(Binary(Implies, Ref("x", Bool), result), Binary(Eq, result, result))
    assertEquals(program.blocks.head.contract.ensures.map(_.predicate), expected)
    assertEquals(program.flows.head.contract.ensures.map(_.predicate), expected)

  test("checks explicit return label collisions and provides result for unlabeled returns"):
    for (kind, body) <- List("block" -> "Return x.", "flow" -> "copy = x") do
      val unlabeled = s"$kind copy(x: bool) -> bool\n  @ensures result == x\n  $body"
      parse(unlabeled)
      assert(Parser.parseProgramDef(unlabeled.replace("result == x", "copy == x")).isLeft)
      val collision = unlabeled.replace("-> bool", "-> x: bool")
      val report = expectFailure(Parser.parseProgramDef(collision))
      assert(render(report).contains("Output label 'x' conflicts with an input name"))
      assertEquals(report.diagnostics.head.source.map(_.line), Some(2))

  test("rejects invalid names, types, ranges, syntax and out-of-scope expressions on the clause line"):
    List(
      "@requires result > 0",
      "@requires out == x",
      "@ensures local == x",
      "@ensures result",
      "@ensures result == y",
      "@requires 1 + x == 2 + y",
      "@ensures result == 2147483648",
      "@ensures -2147483649 == x",
      "@requires y < 9223372036854775808",
      "@requires x and true",
      "@requires true < false",
      "@requires x / 2 == 3",
      "@ensures result % 2 == 0",
      "@requires f(x)",
      "@requires text == text",
      "@requires 2.0 == x",
      "@requires x ==",
      "@ensures (result == x",
      "@ensures",
      "@requires x + 1",
      "@requires x != true"
    ).foreach { directive =>
      val source = s"flow F(x: int, y: long, text: string) -> out: int\n  $directive\n  local = x\n  out = local"
      val diagnostic = expectFailure(Parser.parseProgramDef(source)).diagnostics.head
      assertEquals(diagnostic.source.map(_.line), Some(2), directive)
    }

  test("reserves result only on contracted declarations and forbids misplaced contracts"):
    parse("flow F(result: int) -> r: int\n  r = result")
    List(
      "flow F(result: int) -> r: int\n  @ensures true\n  r = result",
      "block b(result: bool) -> bool\n  @requires true\n  Return result.",
      "block b() -> int\n  Return zero.\n  @ensures true",
      "flow F() -> x: int\n  x = 0\n  @ensures true",
      "effect print()\n  @effects console.write\n  @requires true\n  Print a line.",
      "builtin print() -> unit\n  @ensures true\n  @effects console.write",
      "asset js()\n  @content-type text/javascript\n  @ensures true\n  A script.",
      "static asset js()\n  @content-type text/javascript\n  @requires true\n  code"
    ).foreach(source => assert(Parser.parseProgramDef(source).isLeft, source))

  test("inferred effects invalidate contracts even through a helper"):
    val report = expectFailure(
      Parser.parseProgramDef(
        """effect write()
        |  @effects console.write
        |  Print a message.
        |flow helper() -> x: int
        |  _ = write()
        |  x = 1
        |flow Main() -> r: int
        |  @ensures result > 0
        |  r = helper()""".stripMargin
      )
    )
    assert(render(report).contains("Effectful flow"), render(report))
    assertEquals(report.diagnostics.head.source.map(_.line), Some(8))

  test("transitive flow contracts and diagnostics retain the imported file and exact column"):
    val dir = Files.createTempDirectory("formosa-contracts-")
    val leaf = dir.resolve("leaf.fz")
    val helper = dir.resolve("helper.fz")
    val main = dir.resolve("main.fz")
    try
      Files.writeString(leaf, "flow first(x: int) -> y: int\n  @ensures result == x\n  y = x")
      Files.writeString(
        helper,
        "@import leaf.fz\nflow second(x: int) -> y: int\n  @ensures result == x\n  y = first(x)"
      )
      Files.writeString(main, "@import helper.fz\nflow Main() -> y: int\n  @ensures result == 1\n  y = second(1)")
      val flows = unwrap(Parser.parseProgramDef(main)).flows
      assertEquals(flows.map(_.name), List("first", "second", "Main"))
      assertEquals(flows.head.contract.ensures.head.source.path, leaf.toString)
      Files.writeString(leaf, "flow first(x: int) -> y: int\n  @ensures result == bad\n  y = x")
      val ref = expectFailure(Parser.parseProgramDef(main)).diagnostics.head.source.get
      assertEquals((ref.path, ref.line, ref.column), (leaf.toString, 2, Some(22)))
    finally List(main, helper, leaf, dir).foreach(Files.deleteIfExists)
