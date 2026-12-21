package verification.smt

import lang.*
import lang.model.FormosaType.{Bool, Int32, Int64}
import lang.verification.{Operator, VerificationCondition}
import lang.verification.Predicate.*
import lang.verification.VerificationResult.*
import testsupport.TestSupport.*

class Z3VerifierSuite extends munit.FunSuite:
  private val arg = Ref("user_supplied_name", Int32)
  private val goal = Binary(Operator.Gt, Binary(Operator.Add, arg, Number(1, Int32)), arg)
  private val condition = VerificationCondition("caller", "increment", None, Nil, goal, Map("x" -> arg))

  private def stub(response: Option[String]): Z3Toolchain = new Z3Toolchain:
    def run(script: String, modelRequest: Option[String], timeoutSeconds: Int) =
      assertEquals(timeoutSeconds, 10)
      assert(script.contains("(set-logic QF_BV)"))
      assert(script.contains("(assert (not (bvsgt (bvadd v0 (_ bv1 32)) v0)))"))
      assert(!script.contains("user_supplied_name"))
      assertEquals(modelRequest, Some("(get-value (o0))"))
      Right(response)

  private def verify(response: Option[String]) = new Z3Verifier(toolchain = stub(response)).verify(condition)

  test("uses internal symbols and only accepts definitive solver responses"):
    assertEquals(unwrap(verify(Some("unsat"))), Proven)
    assertEquals(unwrap(verify(Some("sat\n((o0 #xffffffff))"))), Counterexample(Map("x" -> "-1")))
    assert(unwrap(verify(Some("unknown"))).isInstanceOf[Unknown])
    assert(unwrap(verify(None)).isInstanceOf[Unknown])

  test("rejects invalid solver output and incomplete, duplicate or ill-typed observations"):
    List(
      "",
      "maybe",
      "sat",
      "sat\n()",
      "unsat\n(error bad)",
      "sat\n((o0 true))",
      "sat\n((o0 #xff))",
      "sat\n((o1 #xffffffff))",
      "sat\n((o0 #xffffffff) (o0 #xffffffff))",
      "sat\n((o0 #xffffffff) bad)"
    ).foreach { response =>
      val report = expectFailure(verify(Some(response)))
      assertEquals(report.diagnostics.head.domain, DiagnosticDomain.verification)
    }

  test("decodes decimal, binary and hexadecimal bitvectors with signed widths and reordered booleans"):
    val observations = List(
      Observation("o0", "large", Int64),
      Observation("o1", "ok", Bool),
      Observation("o2", "small", Int32),
      Observation("o3", "negative", Int32)
    )
    val model = """((o1 false) (o0 (_ bv9223372036854775808 64))
                  | (o2 #b10000000000000000000000000000000) (o3 #xfffffffe))""".stripMargin
    assertEquals(
      SmtModelDecoder.decode(model, observations),
      Some(
        Map(
          "large" -> Long.MinValue.toString,
          "ok" -> "false",
          "small" -> Int.MinValue.toString,
          "negative" -> "-2"
        )
      )
    )

  test("missing Z3 executable produces a toolchain diagnostic"):
    val verifier = new Z3Verifier(toolchain = Z3Toolchain.external("/nonexistent/formosa-test-z3"))
    val report = expectFailure(verifier.verify(condition))
    assert(render(report).contains("FORMOSA_Z3_PATH"))
