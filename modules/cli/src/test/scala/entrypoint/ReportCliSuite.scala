package entrypoint

import lang.Block
import lang.parser.Parser
import testsupport.TestSupport.*

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using

class ReportCliSuite extends munit.FunSuite:
  import ReportFixtures.*

  private def requireSolver(): Unit =
    val available = sys.env.contains("FORMOSA_Z3_PATH") ||
      sys.env.getOrElse("PATH", "").split(java.io.File.pathSeparator).exists(d => Files.isExecutable(Path.of(d, "z3")))
    assume(available, "Install Z3 for report integration tests")

  private def invoke(root: Path, args: String*): (Int, String) =
    val stdout = ByteArrayOutputStream()
    val stderr = ByteArrayOutputStream()
    val exit = Console.withOut(PrintStream(stdout)) {
      Console.withErr(PrintStream(stderr)) {
        Main.run(Array("report") ++ args, () => fail("Offline report requested provider settings"), root)
      }
    }
    assertEquals(stderr.toString("UTF-8"), "")
    exit.value -> stdout.toString("UTF-8")

  private def json(root: Path, expected: Int, args: String*): ujson.Value =
    val (exit, output) = invoke(root, (args :+ "--json")*)
    assertEquals(exit, expected, output)
    val result = ujson.read(output)
    assertEquals(result("success").bool, expected == 0)
    assertEquals(result("schemaVersion").num, 1.0)
    result

  private def snapshot(root: Path) =
    Using.resource(Files.walk(root)) { stream =>
      stream.iterator.asScala
        .filter(Files.isRegularFile(_))
        .map { path =>
          path -> (Files.getLastModifiedTime(path), Files.readAllBytes(path).toList)
        }
        .toMap
    }

  test("ordinary artifacts and test declarations do not establish proof or test success"):
    requireSolver()
    withCache { root =>
      val (exit, text) = invoke(root, clamp)
      assertEquals(exit, 0)
      assert(text.contains("CONDITIONAL") && text.contains("Assumes: clamp"), text)
      assert(text.contains("ASSUMED") && text.contains("2 tests declared, execution unconfirmed"), text)
      assertEquals(snapshot(root).size, 0)
      val program = unwrap(Parser.parseProgramDef(Path.of(clamp)))
      storage(root).storeBlock(Block(program.blocks.head, "ordinary artifact"))
      val result = json(root, 1, clamp, "--require-proven", "Main", "--require-proven", "clamp")
      assertEquals(result("requirements").arr.map(_("satisfied").bool).toList, List(false, false))
      val block = result("callables")(1)
      assertEquals(block("proof")("state").str, "missing")
      assert(!block("tests")("confirmed").bool)
      assertEquals(block("tests")("names").arr.map(_.str).toList, List("below minimum", "above maximum"))
    }

  test("replay discharges both requirements offline and repeated reports leave all cache files untouched"):
    requireSolver()
    withCache { root =>
      val proof = storeClamp(root, unwrap(Parser.parseProgramDef(Path.of(clamp))))
      val before = snapshot(root)
      val args = List(clamp, "--require-proven", "Main", "--require-proven", "clamp", "--json")
      val first = invoke(root, args*)
      assertEquals(first._1, 0, first._2)
      assertEquals(invoke(root, args*), first)
      val result = ujson.read(first._2)
      assertEquals(result("summary")("proven").num, 2.0)
      assertEquals(result("requirements").arr.map(_("satisfied").bool).toList, List(true, true))
      assertEquals(result("callables")(0)("assumptions").arr.size, 0)
      val block = result("callables")(1)
      assertEquals(block("proof")("state").str, "matching")
      assertEquals(block("proof")("replay").str, "proven")
      assert(block("tests")("confirmed").bool)
      val text = invoke(root, clamp)._2
      assert(text.contains("2 tests passed during generation") && text.contains("replayed successfully"), text)
      val stale = json(root, 0, clamp, "--timeout", "11")
      assertEquals(stale("callables")(1)("proof")("state").str, "stale")
      assert(!stale("callables")(1)("tests")("confirmed").bool)
      assertEquals(snapshot(root), before)
      Files.writeString(proof, "{}")
      val corrupt = json(root, 1, clamp, "--require-proven", "Main")
      assertEquals(corrupt("callables")(1)("proof")("state").str, "corrupt")
      assertEquals(corrupt("callables")(0)("assumptions")(0).str, "clamp")
    }

  test("a contracted block under an unchecked entrypoint is replayed and can be required independently"):
    requireSolver()
    withCache { root =>
      val src = Files.readString(Path.of(clamp)).replace("  @ensures result >= 0\n  @ensures result <= 100\n", "")
      val path = Files.writeString(root.resolve("main.fz"), src)
      storeClamp(root, unwrap(Parser.parseProgramDef(path)))
      val result = json(root, 0, path.toString, "--require-proven", "clamp")
      assertEquals(result("callables")(0)("status").str, "unchecked")
      assertEquals(result("callables")(1)("status").str, "proven")
      val mixed = json(root, 1, path.toString, "--require-proven", "clamp", "--require-proven", "Main")
      assertEquals(mixed("requirements").arr.map(_("satisfied").bool).toList, List(true, false))
    }

  test("overflow retains a source-linked signed counterexample in one JSON document"):
    requireSolver()
    withCache { root =>
      val path = "examples/verification-overflow.fz"
      val result = json(root, 1, path)
      val main = result("callables")(0)
      assertEquals(main("status").str, "failed")
      val property = main("properties").arr.find(_("outcome").str == "failed").get
      assertEquals(property("counterexample")("x").str, "2147483647")
      assertEquals(property("counterexample")("result").str, "-2147483648")
      assertEquals(property("source")("line").num, 7.0)
      assertEquals(property("source")("column").num, 12.0)
      val text = invoke(root, path)._2
      assert(text.contains("verification-overflow.fz:7:12") && text.contains("result = -2147483648"), text)
    }

  test("inconsistent contracts fail and explicit proof requests never fall back to Z3"):
    requireSolver()
    withCache { root =>
      val file = Files.writeString(
        root.resolve("bad.fz"),
        """block impossible() -> int
          |  @ensures result < result
          |  Return a number.
          |flow Main() -> r: int
          |  r = impossible()""".stripMargin
      )
      val bad = json(root, 1, file.toString)
      assertEquals(bad("callables")(1)("status").str, "failed")
      val result = json(root, 1, "examples/verified-explicit.fz")
      assertEquals(result("summary")("inconclusive").num, 1.0)
      val properties = result("callables")(0)("properties")
      assertEquals(properties(0)("explicitProof").str, "rightIdentity")
      assert(properties(0)("message").str.contains("--proofs"))
      assertEquals(properties(1)("outcome").str, "unchecked")
    }

  test("explicit proof files apply only to reachable flows"):
    assume(sys.env.contains("FORMOSA_ANTT_HOME"), "Build the pinned AnTT checker")
    requireSolver()
    withCache { root =>
      val proofs = "examples/verified-explicit.proof"
      val result = json(root, 0, "examples/verified-explicit.fz", "--proofs", proofs, "--timeout", "30")
      assertEquals(result("callables").arr.map(_("name").str).toList, List("Main"))
      assertEquals(result("callables")(0)("status").str, "proven")
      val unused = json(root, 1, clamp, "--proofs", proofs)
      assert(unused("diagnostics")(0)("message").str.contains("No selected flow"))
    }

  test("invalid inputs return a single JSON error and a program without contracts needs no solver"):
    withCache { root =>
      val file = Files.writeString(root.resolve("bad.fz"), "invalid source")
      for args <- List(
          List(file.toString),
          List("missing.fz"),
          List(clamp, "--timeout", "0"),
          List(clamp, "--timeout", "bad"),
          List(clamp, "--require-proven", "missing", "--unknown")
        )
      do assert(json(root, 1, args*)("diagnostics").arr.nonEmpty)
      val result = json(root, 0, "examples/first.fz")
      val main = result("callables")(0)
      assertEquals(main("status").str, "unchecked")
      assertEquals(main("tests")("count").num, 1.0)
      assert(!main("tests")("confirmed").bool)
      assertEquals(main("proof"), ujson.Null)
    }

  test("an unavailable proof file preserves the results of independent automatic checks"):
    requireSolver()
    withCache { root =>
      val file = Files.writeString(
        root.resolve("explicit.fz"),
        """flow automatic(x: int) -> y: int
          |  @ensures result == x
          |  y = x
          |flow Main(x: int) -> r: int
          |  @ensures result == x
          |  @proof identity
          |  r = automatic(x)""".stripMargin
      )
      val missing = root.resolve("missing.proof")
      val result = json(root, 1, file.toString, "--proofs", missing.toString, "--require-proven", "automatic")
      assertEquals(result("callables")(0)("status").str, "inconclusive")
      assertEquals(result("callables")(1)("status").str, "proven")
      assert(result("requirements")(0)("satisfied").bool)
      assert(result("diagnostics")(0)("message").str.contains(missing.toString))
    }

  test("unneeded contracts on unreachable paths do not make the proof conditional"):
    requireSolver()
    withCache { root =>
      val file = Files.writeString(
        root.resolve("branch.fz"),
        """block fallback() -> int
          |  @ensures result == 2
          |  Return two.
          |flow Main(ready: bool) -> r: int
          |  @requires ready
          |  @ensures result == 1
          |  r = if ready then 1 else fallback()""".stripMargin
      )
      val result = json(root, 0, file.toString, "--require-proven", "Main")
      assertEquals(result("callables")(0)("assumptions").arr.size, 0)
      assertEquals(result("callables")(1)("status").str, "unchecked")
    }

  test("flight rules are independently required and failed decisions retain their named counterexample"):
    requireSolver()
    withCache { root =>
      val dir = Path.of("examples/flight-control-system")
      val args = List("--require-proven", "canTransition")
      val valid = json(root, 0, (dir.resolve("main.fz").toString :: args)*)
      val policy = valid("callables").arr.find(_("name").str == "canTransition").get
      assertEquals(policy("status").str, "proven")
      assertEquals(policy("assumptions").arr.size, 0)
      assertEquals(policy("properties").arr.size, 4)
      for name <- List("main.fz", "api.fz", "domain.fz", "config.fz", "ui.fz") do
        val text = Files.readString(dir.resolve(name))
        val changed = text.replace("case Cancelled: false", "case Cancelled: toStatus in {Departed}")
        Files.writeString(root.resolve(name), changed)
      val broken = root.resolve("main.fz").toString :: args
      val failed = json(root, 1, broken*)
      val entry = failed("callables").arr.find(_("name").str == "canTransition").get
      assertEquals(entry("status").str, "failed")
      val property = entry("properties").arr.find(_("outcome").str == "failed").get
      assertEquals(property("counterexample")("fromStatus").str, "FlightStatus.Cancelled")
      assertEquals(property("counterexample")("toStatus").str, "FlightStatus.Departed")
      assertEquals(property("counterexample")("result").str, "true")
      val (code, text) = invoke(root, broken*)
      assertEquals(code, 1)
      assert(text.contains("domain.fz:") && text.contains("toStatus = FlightStatus.Departed"), text)
    }
