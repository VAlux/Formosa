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

  private def writeGrade(base: Path): Path =
    Files.writeString(base.resolve("grade.fz"), Files.readString(Path.of(clamp)).replace("Main(", "grade("))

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
    assertEquals(result("schemaVersion").num, 2.0)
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

  /** Make a tampered bundle internally consistent, so only semantic checks can reject it. */
  private def reseal(out: Path): Unit =
    val path = out.resolve("formosa.lock.json")
    val lock = ujson.read(Files.readString(path))
    lock("evidence") = ujson.Obj.from(files(out.resolve("_formosa")).map { f =>
      out.relativize(f).toString -> ujson.Str(digest(Files.readString(f)))
    }.sortBy(_._1))
    Files.writeString(path, lock.render(2))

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

  test("verified block evidence survives relocation and is never inherited by a replacement"):
    requireSolver()
    withCache { base =>
      val file = writeGrade(base)
      val path = file.toString
      val program = unwrap(Parser.parseProgramDef(file))
      storeClamp(base, program)
      val saved = base.resolve("saved")
      val out = base.resolve("out")
      val empty = base.resolve("empty-cache")
      invoke(base, 0, fresh(path, "grade", saved)*)
      val before = report(empty, path, saved, 0, "grade")
      assertEquals(before("callables")(1)("proof")("replay").str, "proven")
      val replacement = Files.writeString(base.resolve("clamp.go"),
        "package policy\nfunc clamp(x, low, high int32) int32 { return min(high, max(low, x)) }")
      invoke(base, 0, (fresh(path, "grade", out) ++ List("--replace", s"clamp=$replacement"))*)
      val after = report(base, path, out, 1, "grade")
      assertEquals(after("callables")(0)("status").str, "conditional")
      assertEquals(after("callables")(0)("assumptions")(0).str, "clamp")
      assertEquals(after("callables")(1)("status").str, "assumed")
      report(base, path, out, 1, "clamp")
      invoke(empty, 0, "export", path, "--from", saved.toString, "--out", out.toString)
      assertEquals(report(empty, path, out, 0, "grade"), before)
      val stale = report(empty, path, out, 1, "grade", "--timeout", "11")
      assertEquals(stale("callables")(1)("proof")("state").str, "stale")
      val pin = ujson.read(Files.readString(out.resolve("_formosa/backends/go/lock.json")))("clamp")
      val digest = pin("ref").str.stripPrefix("sha256:")
      val shard = out.resolve(s"_formosa/backends/go/sha256/${digest.take(2)}/${digest.slice(2, 4)}/$digest")
      val proof = shard.resolve(s"proofs/${pin("proof").str}.json")
      assert(!Files.readString(proof).contains("/private/tmp"))
      Files.writeString(proof, "{}")
      assert(report(base, path, out, 1, "grade")("diagnostics").arr.nonEmpty)
      Files.writeString(file, Files.readString(file).replace("result <= 100", "result <= 101"))
      assert(report(empty, path, saved, 1, "grade")("diagnostics").arr.nonEmpty)
    }

  test("each evidence layer is checked and a proof for another contract earns no credit"):
    withCache { base =>
      val file = writeGrade(base)
      val path = file.toString
      storeClamp(base, unwrap(Parser.parseProgramDef(file)))
      val out = base.resolve("out")
      invoke(base, 0, fresh(path, "grade", out)*)
      def rejects(file: Path, text: String, expected: String, sealing: Boolean = false): Unit =
        val before = Files.readString(file)
        val lock = Files.readString(out.resolve("formosa.lock.json"))
        Files.writeString(file, text)
        if sealing then reseal(out)
        val output = report(base, path, out, 1, "grade")("diagnostics")(0)("message").str
        assert(output.contains(expected), output)
        Files.writeString(file, before)
        Files.writeString(out.resolve("formosa.lock.json"), lock)
      val evidence = files(out.resolve("_formosa"))
      assertEquals(evidence.size, 4)
      for file <- evidence do
        rejects(file, Files.readString(file) + " ", out.relativize(file).toString)
      val artifact = evidence.find(_.toString.endsWith(".go")).get
      val changed = Files.readString(artifact).replace("return", "return 1 +")
      rejects(artifact, changed, "Artifact digest mismatch", sealing = true)
      val proof = evidence.find(_.toString.contains("/proofs/")).get
      rejects(proof, "{}", "Proof digest mismatch", sealing = true)

      // Contracts are not part of a pin's definition digest. The proof record must catch the difference.
      val other = Files.createDirectory(base.resolve("other"))
      val weak = Files.writeString(other.resolve("grade.fz"),
        Files.readString(file).replace("  @ensures result <= high\n", ""))
      storeClamp(other, unwrap(Parser.parseProgramDef(weak)))
      invoke(other, 0, fresh(weak.toString, "grade", other.resolve("out"))*)
      files(out.resolve("_formosa")).foreach(Files.delete)
      for source <- files(other.resolve("out/_formosa")) do
        val target = out.resolve(other.resolve("out").relativize(source))
        Files.createDirectories(target.getParent)
        Files.copy(source, target)
      reseal(out)
      val stolen = report(base, path, out, 1, "grade")("diagnostics")(0)("message").str
      assert(stolen.contains("contract or verification semantics changed"), stolen)
    }

  test("a restored verified block is sent to the solver again"):
    withCache { base =>
      val file = writeGrade(base)
      val program = unwrap(Parser.parseProgramDef(file))
      storeClamp(base, program)
      val out = base.resolve("out")
      invoke(base, 0, fresh(file.toString, "grade", out)*)
      val bundle = unwrap(PolicyExports.open(program, out, _ => Right(GoBackend)))
      val replayed = scala.collection.mutable.Set.empty[String]
      val solver = new ConfiguredVerifier:
        val configuration = new Z3Verifier().configuration
        def verify(vc: VerificationCondition) =
          replayed += vc.callable
          Right(VerificationResult.Unknown("offline"))
      val result = unwrap(GuaranteeReporter.collect(bundle.selection.release, file.toString, solver,
        required = List("grade"), inspect = bundle.pins.inspect(_, solver), exported = Some(bundle.identity)))
      assert(replayed.exists(_.contains("clamp")), replayed.toString)
      assert(!result.success)
    }

  test("standard library blocks export without local pins and restore from the bundle"):
    withCache { base =>
      val path = Files.writeString(base.resolve("limit.fz"),
        """@import std/foundation.fz
          |
          |flow withinLimit(amount: int, limit: int) -> ok: bool
          |  @ensures amount == limit implies ok
          |  ok = amount == limit or not between(amount, limit, 2147483647)
          |
          |  test over the limit
          |    expect withinLimit(abs(-6), 5) == false
          |""".stripMargin).toString
      val out = base.resolve("out")
      val copy = base.resolve("copy")
      val empty = base.resolve("empty")
      invoke(empty, 0, fresh(path, "withinLimit", out)*)
      assert(!Files.exists(empty))
      assert(files(out).exists(_.endsWith("files/between.go")))
      val release = files(out).filter(_.getParent == out).map(Files.readString(_)).mkString
      assert(release.contains("func between(") && !release.contains("func abs("))
      invoke(empty, 0, "export", path, "--from", out.toString, "--out", copy.toString)
      val pins = out.resolve("_formosa/backends/go/lock.json")
      Files.writeString(pins, "{}")
      reseal(out)
      assert(invoke(empty, 1, "report", path, "--export", out.toString).contains("Cannot export pin 'abs'"))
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

  test("ordinary pins also work without local state and retain their assumptions"):
    requireSolver()
    withCache { base =>
      val file = writeGrade(base)
      val block = unwrap(Parser.parseProgramDef(file)).blocks.head
      val code = "package main\nfunc clamp(x, low, high int32) int32 { return min(high, max(low, x)) }"
      val out = base.resolve("saved")
      val copy = base.resolve("restored")
      val empty = base.resolve("empty")
      val args = fresh(file.toString, "grade", out)
      assert(invoke(base, 1, args*).contains("Cannot export pin"))
      storage(base).storeBlock(fixture(block, code))
      invoke(base, 0, args*)
      invoke(empty, 0, "export", file.toString, "--from", out.toString, "--out", copy.toString)
      val result = report(empty, file.toString, copy, 1, "grade")
      assertEquals(result("callables")(1)("status").str, "assumed")
      assert(result("callables")(1)("tests")("confirmed").bool)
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
