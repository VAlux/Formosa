package verification.antt

import lang.{Result, SourceRef}
import lang.model.FormosaType.{Int32, Int64}
import lang.verification.*
import lang.verification.Predicate.*
import lang.verification.VerificationResult.*
import testsupport.TestSupport.*

import java.nio.file.{Files, Path}

class AnttVerifierSuite extends munit.FunSuite:
  private val request = ProofRequest("lemma", SourceRef("file.fz", 3))
  private val x = Ref("untrusted_name", Int32)
  private val condition = VerificationCondition(
    "Main", "identity", None, Nil, Binary(Operator.Eq, x, x), proof = Some(request)
  )

  private def withProof[A](text: String)(f: Path => A): A =
    val path = Files.createTempFile("Formosa checked ", ".proof")
    try f(Files.writeString(path, text))
    finally Files.deleteIfExists(path)

  test("proof files admit applications and reject directives, holes, malformed terms and duplicate bindings"):
    for bad <- List("?", "axiom", "done\npub goal = done", "done --", "goal", "from std use x", "(done",
        "()", "done\nlemma = done", "done\u2028axiom") do
      withProof(s"lemma = $bad")(path => assert(ProofTerm.read(path).isLeft, bad))
    withProof("// header\nlemma = identityProof (sameWord v0)") { path =>
      assertEquals(unwrap(ProofTerm.read(path))("lemma").text, "identityProof (sameWord v0)")
    }

  test("the encoder owns binders and the exact hypothesis and goal independently of proof bodies"):
    withProof("lemma = sameWord v0") { path =>
      val terms = unwrap(ProofTerm.read(path))
      val query = condition.copy(assumptions = List(Truth(true)))
      val src = AnttEncoder.encode(query, terms("lemma"))
      assert(src.contains("pub goal : (v0 : Int32) → Given on (Holds (equalWord v0 v0))"), src)
      assert(src.contains("goal v0 h0 = sameWord v0"), src)
      assert(!src.contains("untrusted_name"))
      val changed = AnttEncoder.encode(query.copy(goal = Truth(false)), terms("lemma"))
      assert(changed.contains("Given on (Holds off)"))
    }

  test("only explicit proofs go to AnTT and a missing term or timeout cannot fall back to Z3"):
    val automatic = new Verifier:
      def verify(vc: VerificationCondition) = Right(Counterexample(Map.empty))
    val timeout = new AnttToolchain:
      def check(text: String, seconds: Int): Result[VerificationResult] = Right(Unknown("timeout"))
    withProof("lemma = sameWord v0") { path =>
      val verifier = new AnttVerifier(unwrap(ProofTerm.read(path)), timeout, 1)
      val pair = Verifier.route(automatic, verifier)
      assertEquals(unwrap(pair.verify(condition)), Unknown("timeout"))
      assertEquals(unwrap(pair.verify(condition.copy(proof = None))), Counterexample(Map.empty))
      assert(pair.verify(condition.copy(proof = Some(request.copy(name = "missing")))).isLeft)
    }

  test("the external checker requires a pinned installation"):
    assert(render(expectFailure(AnttToolchain.load(None))).contains("FORMOSA_ANTT_HOME"))
    assert(AnttToolchain.load(Some(Path.of("local"))).isLeft)
    val dir = Files.createTempDirectory("untrusted-antt")
    val bin = Files.createDirectory(dir.resolve("bin"))
    val tools = List(bin.resolve("antt"), bin.resolve("antt-core"))
    val manifest = dir.resolve("manifest")
    try
      tools.foreach { path =>
        Files.writeString(path, "different contents")
        assert(path.toFile.setExecutable(true))
      }
      Files.writeString(manifest, "wrong revision\n")
      assert(render(expectFailure(AnttToolchain.load(Some(dir)))).contains("mismatch"))
    finally (tools ++ List(manifest, bin, dir)).foreach(Files.deleteIfExists)

  test("a success marker alone cannot certify an unrelated theorem or a proof depending on axioms"):
    val valid = s"""-- content hash of the statement of "Formosa.Proof.goal": ${"a" * 64}; 0 level parameters
                   |-- it rests on 6 other items; items that took an answer from native code: 0; axioms: none
                   |passed""".stripMargin
    assert(AnttToolchain.accepted(valid))
    for wrong <- List("passed", valid.replace("goal", "other"), valid.replace("none", "x"), valid + " failed") do
      assert(!AnttToolchain.accepted(wrong))

  private def real(body: String)(f: Verifier => Unit): Unit =
    assume(sys.env.contains("FORMOSA_ANTT_HOME"), "Build the pinned checker with scripts/prepare-antt.sh")
    withProof(s"lemma = $body")(path => f(unwrap(AnttVerifier.load(path, 30))))

  test("real checker accepts induction, rejects a changed theorem and rechecks in a fresh cache"):
    real("sameWord v0") { verifier =>
      assertEquals(unwrap(verifier.verify(condition)), Proven)
      assert(verifier.verify(condition.copy(goal = Binary(Operator.Ne, x, x))).isLeft)
      assertEquals(unwrap(verifier.verify(condition)), Proven)
    }

  test("real checker verifies conditional hypotheses and rejects the same term without its assumption"):
    real("h0") { verifier =>
      val query = condition.copy(assumptions = List(condition.goal))
      assertEquals(unwrap(verifier.verify(query)), Proven)
      assert(verifier.verify(condition).isLeft)
    }

  test("real checker computes signed boundaries and wrapping arithmetic at both widths"):
    real("done") { verifier =>
      for (width, min, max) <- List((Int32, Int.MinValue.toLong, Int.MaxValue.toLong),
                                     (Int64, Long.MinValue, Long.MaxValue)) do
        val lo = Number(min, width)
        val hi = Number(max, width)
        val one = Number(1, width)
        val wrapped = Binary(Operator.Eq, Binary(Operator.Add, hi, one), lo)
        val ordered = Binary(Operator.Lt, lo, hi)
        val goal = Choose(ordered, wrapped, Truth(false))
        assertEquals(unwrap(verifier.verify(condition.copy(goal = goal))), Proven)
        assert(verifier.verify(condition.copy(goal = Not(goal))).isLeft)
    }

  test("real checker computes subtraction, multiplication and signed negation"):
    real("done") { verifier =>
      val product = Binary(Operator.Mul, Number(3, Int32), Number(7, Int32))
      val difference = Binary(Operator.Sub, Number(1, Int32), product)
      val goal = Binary(Operator.Eq, difference, Neg(Number(20, Int32)))
      assertEquals(unwrap(verifier.verify(condition.copy(goal = goal))), Proven)
    }
