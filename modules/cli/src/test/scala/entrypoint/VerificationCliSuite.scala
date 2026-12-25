package entrypoint

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.file.{Files, Path}

class VerificationCliSuite extends munit.FunSuite:
  private def verify(args: String*): (Int, String) =
    val bytes = ByteArrayOutputStream()
    val stream = PrintStream(bytes)
    val code = Console.withOut(stream) {
      Console.withErr(stream) {
        Main.run(Array("verify") ++ args, () => fail("Verification must not initialize provider settings"))
      }
    }
    code.value -> bytes.toString("UTF-8")

  private def requireSolver(): Unit =
    val available = sys.env.contains("FORMOSA_Z3_PATH") ||
      sys.env.getOrElse("PATH", "").split(java.io.File.pathSeparator).exists(d => Files.isExecutable(Path.of(d, "z3")))
    assume(available, "Install Z3 to run CLI integration tests")

  test("rejects invalid requests before invoking the solver"):
    List(
      List("examples/calorie-goal.fz"),
      List("examples/verified-clamp.fz", "--flow", "missing"),
      List("examples/verified-composition.fz", "--flow", "chooseScore"),
      List("examples/verified-clamp.fz", "--timeout", "0"),
      List("examples/verified-clamp.fz", "--timeout", "seconds"),
      List("missing.fz")
    ).foreach { args =>
      val (exit, text) = verify(args*)
      assertEquals(exit, 1)
      assert(text.contains("[verification]"), text)
    }

  test("focused verification reports transitive assumptions without loading configuration"):
    requireSolver()
    val (exit, text) = verify("examples/verified-composition.fz", "--flow", "Main", "--timeout", "30")
    assertEquals(exit, 0, text)
    assert(text.contains("Verified 2 flows under 1 block assumption."), text)
    assert(text.contains("Assumed block contracts:\n  clamp"), text)
    assert(text.contains("Generated block implementations were not checked."), text)

  test("a named proof requires an explicit artifact even when Z3 can prove the formula"):
    val (exit, text) = verify("examples/verified-explicit.fz")
    assertEquals(exit, 1)
    assert(text.contains("--proofs"), text)

  test("explicit proofs are rechecked for each selected flow with no provider settings"):
    assume(sys.env.contains("FORMOSA_ANTT_HOME"), "Build AnTT for end-to-end proofs")
    requireSolver()
    val src = "examples/verified-explicit.fz"
    val (exit, text) = verify(src, "--proofs", "examples/verified-explicit.proof", "--timeout", "30")
    assertEquals(exit, 0, text)
    assert(text.contains("Verified 2 flows under 0 block assumptions."), text)
    assert(text.contains("experimental AnTT"), text)
    val wrong = Files.createTempFile("wrong", ".proof")
    try
      Files.writeString(wrong, "rightIdentity = done")
      val (failed, diagnostic) = verify(src, "--proofs", wrong.toString, "--flow", "Main")
      assertEquals(failed, 1)
      assert(diagnostic.contains(wrong.toString) && !diagnostic.contains("Verified "), diagnostic)
      assert(diagnostic.contains("rightIdentity") && diagnostic.contains("result + 0 == x"), diagnostic)
      assert(!diagnostic.contains("declaration(s) admitted"), diagnostic)
    finally Files.deleteIfExists(wrong)

  test("failed properties and call preconditions exit with signed counterexamples at the original clause"):
    requireSolver()
    val (exit, text) = verify("examples/verification-overflow.fz")
    assertEquals(exit, 1)
    assert(text.contains("x = 2147483647") && text.contains("result = -2147483648"), text)
    assert(text.contains("verification-overflow.fz:2:12"), text)
    assert(text.contains("signed 32-bit"), text)
    val (failed, report) = verify("examples/verification-precondition.fz")
    assertEquals(failed, 1)
    assert(report.contains("verified-clamp.fz:2") && report.contains("limit = -"), report)
    assert(report.contains("clamp.low = 0") && report.contains("clamp.high = -"), report)
    assert(!report.contains("Verified "), report)

  test("parse renders requires and ensures with the source declaration"):
    val bytes = ByteArrayOutputStream()
    val exit = Console.withOut(PrintStream(bytes)) {
      Main.run(Array("parse", "examples/verified-clamp.fz"))
    }
    assertEquals(exit.value, 0)
    val text = bytes.toString("UTF-8")
    assert(text.contains("@requires low <= high") && text.contains("@ensures result >= 0"), text)
