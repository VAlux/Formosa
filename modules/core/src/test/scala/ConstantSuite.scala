import lang.ImportResolver
import lang.model.FormosaType.{Bool, Int32, Int64}
import lang.model.flow.{FlowExpr, FlowLiteral, FlowStmt}
import lang.parser.Parser
import lang.verification.Operator.*
import lang.verification.Predicate.*
import testsupport.TestSupport.*
import versioning.Fingerprint.hash
import versioning.cas.BlockDigests

import java.nio.file.Files

class ConstantSuite extends munit.FunSuite:
  private def parse(src: String) = unwrap(Parser.parseProgramDef(src.stripMargin))

  private def rejects(src: String, expected: String, line: Int): Unit =
    val report = expectFailure(Parser.parseProgramDef(src.stripMargin))
    assert(render(report).contains(expected), render(report))
    assertEquals(report.diagnostics.head.source.map(_.line), Some(line))

  /** Both sources must have the same meaning after parsing. */
  private def same(actual: String, expected: String): Unit =
    val (a, b) = (parse(actual), parse(expected))
    assertEquals(hash(a.flows), hash(b.flows))
    assertEquals(hash(a.orderedFlows), hash(b.orderedFlows))
    assertEquals(hash(a.blocks), hash(b.blocks))

  test("reads numbers, strings and Booleans"):
    val program = parse(
      """const Limit = 28000
        |const Low = -5
        |const Big = 3000000000
        |const Rate = 2.5
        |const Name = "a \"b\""
        |// The last one
        |const Debug = false"""
    )
    assertEquals(
      program.constants.map(_.value),
      List(
        FlowLiteral.Int32(28000),
        FlowLiteral.Int32(-5),
        FlowLiteral.Int64(3000000000L),
        FlowLiteral.Float64(2.5),
        FlowLiteral.Str("a \"b\""),
        FlowLiteral.Bool(false)
      )
    )
    assertEquals(program.constants.map(_.source.line), List(1, 2, 3, 4, 5, 7))
    assertEquals(program.constants(4).render, """const Name = "a \"b\""""")

  test("a constant means the same as its literal in flows, contracts and tests"):
    val source =
      """struct Point
        |  x: long
        |flow slide(y: int, step: int) -> next: int
        |  @requires y >= 0 and y <= Limit
        |  @ensures result <= Limit * 2 or result == -Limit
        |  moved = y + step
        |  next = if moved > Limit then Limit - 1 else moved
        |  test stops at the limit
        |    top = Limit
        |    expect slide(top, Limit) == Limit - 1
        |flow total(n: int) -> sum: long
        |  var left = Limit
        |  var acc = Limit
        |  while left > Limit:
        |    if left == Limit:
        |      acc := acc + 1
        |    left := left - Limit
        |  point = {x: Limit}
        |  copy = {point with x: Limit}
        |  sum = copy.x + Limit"""
    same("const Limit = 28000\n" + source, source.replace("Limit", "28000"))

  test("a constant takes the width that its context needs"):
    val flow = parse(
      """const Limit = 10
        |flow f(n: long, i: int) -> r: long
        |  @requires n < Limit and i < Limit
        |  @ensures result >= -Limit
        |  r = n * Limit"""
    ).flows.head
    val clause = flow.contract.requires.head.predicate
    assertEquals(
      clause,
      Binary(
        And,
        Binary(Lt, Ref("n", Int64), Number(10, Int64)),
        Binary(Lt, Ref("i", Int32), Number(10, Int32))
      )
    )

  test("block contracts and tests use constants without changing the block digest"):
    val source =
      """block cap(n: int) -> int
        |  @requires n >= Low and Strict
        |  @ensures result <= High
        |  Restrict n to at most 100.
        |  test top
        |    expect cap(High) == High"""
    val constants = "const Low = -5\nconst High = 100\nconst Strict = true\n"
    val block = parse(constants + source).blocks.head
    val plain = parse(source.replace("Low", "-5").replace("High", "100").replace("Strict", "true")).blocks.head
    assertEquals(hash(block), hash(plain))
    assertEquals(BlockDigests.defDigest(block, backend = DummyBackend), BlockDigests.defDigest(plain, backend = DummyBackend))
    assertEquals(block.contract.requires.map(_.expression), List("n >= Low and Strict"))
    assertEquals(block.contract.renderInlined, "\n  @requires n >= (-5) and true\n  @ensures result <= 100")

  test("inputs, outputs and local bindings hide a constant"):
    val source =
      """flow inputs(limit: int) -> r: int
        |  @requires limit > 0
        |  @ensures result == limit
        |  r = limit
        |flow locals(n: int) -> r: int
        |  before = LIMIT
        |  limit = n
        |  r = do:
        |    yield limit + before
        |flow loops(n: int) -> r: int
        |  r = loop (limit = LIMIT):
        |    if limit > n then yield limit else recur(limit + 1)
        |flow output() -> limit: int
        |  @ensures limit == 1
        |  limit = 1
        |flow blocks(n: int) -> r: int
        |  var x = 0
        |  if n > 0:
        |    limit = n
        |    x := limit
        |  r = x + LIMIT
        |  test locals
        |    old = LIMIT
        |    limit = 3
        |    expect blocks(limit) == limit + old"""
    // The constant is `limit`. LIMIT marks the uses that still refer to it.
    same("const limit = 7\n" + source.replace("LIMIT", "limit"), source.replace("LIMIT", "7"))

  test("rejects invalid declarations on their own line"):
    rejects("flow f() -> r: int\n  r = 1\nconst A = f()", "Invalid constant", 3)
    rejects("const A = 1 + 2", "Invalid constant", 1)
    rejects("const A", "Expected 'const Name = value'", 1)
    rejects("const A = unit", "Invalid constant", 1)
    rejects("const 1a = 2", "Invalid constant name", 1)
    rejects("const result = 2", "Invalid constant name", 1)
    rejects("const A = 1\n  B = 2", "Unexpected indentation", 2)
    rejects("const A = 1\nconst A = 2", "Constant 'A' is already defined at <input>:1", 2)
    rejects("const f = 1\nflow f() -> r: int\n  r = 1", "same name as another declaration", 1)
    rejects("enum A\n  One\nconst A = 1", "same name as another declaration", 3)

  test("rejects updates and constants of the wrong type"):
    rejects("const A = 1\nflow f() -> r: int\n  A := 2\n  r = A", "without a preceding 'var'", 2)
    rejects("const A = \"x\"\nflow f(n: int) -> r: int\n  r = n + A", "must have the same type", 3)
    val text = "constant 'A' can't be used here"
    rejects("const A = \"x\"\nflow f(n: int) -> r: int\n  @requires n < A\n  r = n", text, 3)
    rejects("const A = 1.5\nblock f(n: int) -> int\n  @requires n < A\n  Return n.", text, 3)
    rejects("const A = true\nflow f(n: int) -> r: int\n  @requires n < A\n  r = n", "Expected int, found bool", 3)

  test("imports share constants with flows and block contracts"):
    val dir = Files.createTempDirectory("formosa-constants-")
    def write(name: String, text: String) = Files.writeString(dir.resolve(name), text)
    val limits = write("limits.fz", "const Limit = 9")
    write("other.fz", "@import limits.fz\nflow capped(n: int) -> r: int\n  r = if n > Limit then Limit else n")
    val main = write(
      "main.fz",
      """@import limits.fz
        |@import other.fz
        |block pick(n: int) -> int
        |  @ensures result <= Limit
        |  Return at most nine.
        |flow Main(n: int) -> r: int
        |  r = capped(n) + Limit""".stripMargin
    )
    val program = unwrap(ImportResolver.load(main))
    assertEquals(program.constants.map(_.name), List("Limit"))
    val bound = Binary(Le, Ref("result", Int32), Number(9, Int32))
    assertEquals(program.blocks.head.contract.ensures.map(_.predicate), List(bound))
    program.flows.last.statements match
      case List(FlowStmt.Let(binding)) =>
        val FlowExpr.Binary(_, _, right, _) = binding.expr: @unchecked
        assertEquals(right, FlowExpr.Literal(FlowLiteral.Int32(9)))
      case other => fail(other.toString)

    write("main.fz", "@import limits.fz\nconst Limit = 10")
    val conflict = expectFailure(ImportResolver.load(main)).diagnostics.head
    assertEquals(conflict.message, s"Constant 'Limit' is already defined at $limits:1")
    assertEquals(conflict.source.map(s => (s.path, s.line)), Some((main.toString, 2)))
