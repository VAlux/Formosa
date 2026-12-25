package verification.smt

import lang.parser.Parser
import lang.verification.ProgramVerifier
import testsupport.TestSupport.*

import java.nio.file.{Files, Path}

class InductionSuite extends munit.FunSuite:
  private val induction = Files.readString(Path.of("examples/verified-induction.fz"))
  private val arrays = Files.readString(Path.of("examples/verified-projections.fz"))

  private def verify(source: String, target: String) =
    assume(sys.env.contains("FORMOSA_Z3_PATH") ||
      sys.env.getOrElse("PATH", "").split(java.io.File.pathSeparator).exists(d => Files.isExecutable(Path.of(d, "z3"))))
    ProgramVerifier.verify(unwrap(Parser.parseProgramDef(source)), new Z3Verifier(), Some(target))

  private def fails(source: String, message: String, target: String = "Main"): Unit =
    val error = render(expectFailure(verify(source, target)))
    assert(error.contains(message), error)

  test("a loop proof reports every contract that it assumes"):
    val blocks = """block isZero(n: int) -> bool
      |  @ensures result == (n == 0)
      |  Return whether n equals zero.
      |
      |block previous(n: int) -> int
      |  @requires n > 0
      |  @ensures result == n - 1
      |  Return the preceding integer.
      |
      |""".stripMargin
    val source = blocks + induction.replace("if i == 0", "if isZero(i)").replace("recur(i - 1)", "recur(previous(i))")
    assertEquals(unwrap(verify(source, "Main")).assumedBlocks, List("isZero", "previous"))

  test("a loop proof checks arbitrary states"):
    val report = unwrap(verify(induction, "Main"))
    assertEquals(report.assumedBlocks, Nil)
    val labels = report.flows.head.obligations
    assert(labels.exists(_.contains("initial invariant")))
    assert(labels.exists(_.contains("preserved invariant")))
    assert(labels.exists(_.contains("strict decrease")))

  test("a bad base, broken invariant, bad exit and nonterminating back edge all fail"):
    fails(induction.replace("i = n", "i = -1"), "initial invariant")
    fails(induction.replace("i <= n", "i == n"), "preserved invariant")
    fails(induction.replace("yield i", "yield 1"), "result == 0")
    fails(induction.replace("recur(i - 1)", "recur(i)"), "strict decrease")
    fails(induction.replace("@decreases i", "@decreases -i"), "nonnegative measure")
    fails(induction.replace("@invariant i >= 0", "@invariant true"), "nonnegative measure")

  test("inductive postconditions require a smaller nonnegative measure and valid preconditions"):
    val report = unwrap(verify(induction, "countdown"))
    assertEquals(report.flows.map(_.name), List("countdown"))
    assert(report.flows.head.obligations.exists(_.contains("strict decrease")))
    fails(induction.replace("countdown(n - 1)", "countdown(n)"), "strict decrease", "countdown")
    fails(induction.replace("countdown(n - 1)", "countdown(-1)"), "precondition", "countdown")
    fails(induction.replace("then 0", "then 1"), "result == 0", "countdown")
    fails(induction.replace("@decreases n", "@decreases n + 1"), "nonnegative measure", "countdown")

  test("field and array projections are independent and every executed index must be safe"):
    unwrap(verify(arrays, "xCoordinate"))
    unwrap(verify(arrays, "select"))
    fails(arrays.replace("value = point.x", "value = point.y"), "Counterexample", "xCoordinate")
    fails(arrays.replace("i < 2", "i <= 2"), "index = 2", "select")
    fails(arrays.replace("i >= 0", "i >= -1"), "index = -1", "select")
    fails(arrays.replace("value = values[i]", "value = values[0]"), "Counterexample", "select")

  test("projection facts survive substitution through other contracted flows"):
    val source = arrays + """
      |flow Main(p: Point, xs: [int: 2]) -> r: int
      |  @requires p.y == 1
      |  @ensures result == xs[1]
      |  r = select(xs, p.y)
      |""".stripMargin
    assertEquals(unwrap(verify(source, "Main")).flows.map(_.name), List("select", "Main"))

  test("Z3 cannot silently discharge an explicit proof"):
    fails(Files.readString(Path.of("examples/verified-explicit.fz")), "--proofs")
