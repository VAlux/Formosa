package entrypoint

import backend.go.GoBackend
import lang.backend.PolicyExports
import lang.compiler.GoToolchain
import lang.parser.Parser
import lang.verification.{ConfiguredVerifier, GuaranteeReporter, VerificationCondition, VerificationResult}
import testsupport.TestSupport.*
import verification.smt.Z3Verifier
import versioning.Fingerprint.digest

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using

class PolicyExportSuite extends munit.FunSuite:
  import ReportFixtures.*
  private val flight = Path.of("examples/flight-control-system")
  private val source = flight.resolve("domain.fz").toString
  private val manual = flight.resolve("manual/transition.go")
  private val consumer = Files.readString(flight.resolve("go-service/consumer_test.go"))

  private def invoke(base: Path, status: Int, args: String*): String =
    val bytes = ByteArrayOutputStream()
    val stream = PrintStream(bytes)
    val exit = Console.withOut(stream) {
      Console.withErr(stream) {
        Main.run(args.toArray, () => fail("Export loaded provider configuration"), base)
      }
    }
    val output = bytes.toString("UTF-8")
    assertEquals(exit.value, status, args.mkString(" ") + "\n" + output)
    output

  private def fresh(path: String, root: String, out: Path) =
    List("export", path, "--backend", "go", "--name", "policy", "--flow", root, "--out", out.toString)

  private def report(base: Path, path: String, out: Path, status: Int, target: String, flags: String*): ujson.Value =
    val args = List("report", path, "--export", out.toString, "--require-proven", target, "--json") ++ flags
    val result = ujson.read(invoke(base, status, args*))
    assertEquals(result("success").bool, status == 0)
    result

  private def checkConsumer(out: Path): Unit =
    val result = GoToolchain.testPackage(out, Some(consumer))
    assert(result.success, result.stderr + result.stdout)

  private def timed[A](label: String)(body: => A): A =
    val start = System.nanoTime()
    val result = body
    if sys.env.contains("FORMOSA_MEASURE_EXPORT") then
      println(s"$label ${(System.nanoTime() - start) / 1000000} ms")
    result

  private def files(root: Path): List[Path] =
    Using.resource(Files.walk(root))(_.iterator.asScala.toList).filter(Files.isRegularFile(_))

  private def requireSolver(): Unit =
    assume(sys.env.contains("FORMOSA_Z3_PATH") || sys.env("PATH").split(":").exists(d =>
      Files.isExecutable(Path.of(d, "z3"))), "Requires Z3")

  test("a flight rule swap keeps the Go caller and examples but changes the proof gate"):
    requireSolver()
    withCache { base =>
      val saved = base.resolve("saved")
      val out = base.resolve("policy")
      val empty = base.resolve("no-cache")
      timed("Initial export")(invoke(base, 0, fresh(source, "canTransition", saved)*))
      val before = timed("Initial report")(report(base, source, saved, 0, "canTransition"))
      invoke(empty, 0, "export", source, "--from", saved.toString, "--out", out.toString)
      checkConsumer(out)
      assertEquals(before("callables").arr.size, 1)
      assertEquals(before("callables")(0)("tests")("count").num, 2.0)
      assert(before("callables")(0)("tests")("confirmed").bool)
      val swap = fresh(source, "canTransition", out) ++ List("--replace", s"canTransition=$manual")
      timed("Swap")(invoke(base, 0, swap*))
      checkConsumer(out)
      val changed = timed("Replacement report")(report(base, source, out, 1, "canTransition"))
      val rule = changed("callables")(0)
      assertEquals(rule("status").str, "assumed")
      assertEquals(rule("origin").str, "replacement")
      assertEquals(rule("tests"), before("callables")(0)("tests"))
      assertNotEquals(changed("export")("digest"), before("export")("digest"))
      timed("Restore")(invoke(empty, 0, "export", source, "--from", saved.toString, "--out", out.toString))
      checkConsumer(out)
      assertEquals(timed("Restored report")(report(empty, source, out, 0, "canTransition")), before)
      assert(!Files.exists(empty))
    }

  test("bad replacements, edited files and extra sources cannot overwrite an existing release"):
    withCache { base =>
      val out = base.resolve("policy")
      val args = fresh(source, "canTransition", out)
      invoke(base, 0, args*)
      val bad = Files.writeString(base.resolve("bad.go"),
        "package policy\nfunc canTransition(a,b FlightStatus) bool { return false }")
      val failure = invoke(base, 1, (args ++ List("--replace", s"canTransition=$bad"))*)
      assert(failure.contains("scheduled flights can be delayed"), failure)
      checkConsumer(out)
      val foreign = Files.writeString(out.resolve("extra.go"), "package policy")
      assert(invoke(base, 1, args*).contains("unlisted export files: extra.go"))
      assert(Files.exists(foreign))
      Files.delete(foreign)
      Files.writeString(out.resolve("policy.go"), "package policy")
      report(base, source, out, 1, "canTransition")
      invoke(base, 1, "export", source, "--from", out.toString, "--out", base.resolve("copy").toString)
    }

  test("restore and report name the source, version and permission problems"):
    withCache { base =>
      val file = Files.writeString(base.resolve("rule.fz"),
        "flow same(x: int) -> y: int\n  @ensures result == x\n  y = x\n")
      val out = base.resolve("out")
      invoke(base, 0, fresh(file.toString, "same", out)*)
      val plain = Files.createDirectory(base.resolve("plain"))
      assertEquals(Files.getPosixFilePermissions(out), Files.getPosixFilePermissions(plain))
      val lock = out.resolve("formosa.lock.json")
      val text = Files.readString(lock)
      Files.writeString(file, Files.readString(file).replace("result == x", "result >= x"))
      assert(invoke(base, 1, "report", file.toString, "--export", out.toString)
        .contains("Changed Formosa callables: same"))
      val data = ujson.read(text)
      data("target")("lowering") = "go-policy-v0"
      data("release") = digest(ujson.Arr(data("target"), data("name"), data("root"), data("files")).render())
      data("receipt")("release") = data("release")
      Files.writeString(lock, data.render(2))
      assert(invoke(base, 1, "report", file.toString, "--export", out.toString).contains("Incompatible export"))
    }

  test("selection errors and conflicting restore flags never publish"):
    withCache { base =>
      val out = base.resolve("out")
      val args = fresh(source, "canTransition", out)
      val replace = List("--replace", s"canTransition=$manual")
      assert(invoke(base, 1, args.map(a => if a == "go" then "rust" else a)*).contains("Unsupported backend"))
      assert(invoke(base, 1, (args ++ replace ++ replace)*).contains("Only one"))
      assert(invoke(base, 1, (args ++ List("--from", "saved"))*).contains("cannot be combined"))
      assert(invoke(base, 1, (args ++ List("--replace", s"filterFlightsJson=$manual"))*).contains("unreachable"))
      assert(!Files.exists(out))
    }

  test("a replaced flow is opaque through multiple callers"):
    requireSolver()
    withCache { base =>
      val path = Files.writeString(base.resolve("id.fz"),
        """flow same(x: int) -> y: int
          |  @ensures result == x
          |  y = x
          |
          |flow middle(x: int) -> y: int
          |  @ensures result == x
          |  y = same(x)
          |
          |flow outer(x: int) -> y: int
          |  @ensures result == x
          |  y = middle(x)
          |""".stripMargin).toString
      val out = base.resolve("out")
      val file = Files.writeString(base.resolve("same.go"), "package policy\nfunc same(x int32) int32 { return x }")
      invoke(base, 0, (fresh(path, "outer", out) ++ List("--replace", s"same=$file"))*)
      val result = report(base, path, out, 1, "outer")
      assertEquals(result("callables")(0)("assumptions")(0).str, "same")
      assertEquals(result("callables")(0)("status").str, "conditional")
    }
