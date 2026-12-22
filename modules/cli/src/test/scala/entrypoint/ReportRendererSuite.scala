package entrypoint

import lang.parser.Parser
import lang.verification.*
import testsupport.TestSupport.*

class ReportRendererSuite extends munit.FunSuite:
  test("text and JSON retain source, proof name and exact 64-bit values for failed explicit goals"):
    val source =
      """flow Main(x: long) -> r: long
        |  @ensures result > x
        |  @proof greater
        |  r = x""".stripMargin
    val verifier = new Verifier:
      def verify(vc: VerificationCondition) =
        Right(VerificationResult.Counterexample(Map("x" -> Long.MaxValue.toString, "result" -> Long.MaxValue.toString)))
    val result = unwrap(
      GuaranteeReporter.collect(
        unwrap(Parser.parseProgramDef(source)),
        "identity.fz",
        verifier,
        List("Main"),
        List("IR lowering")
      )
    )
    val json = ujson.read(ReportRenderer.json(result))
    assertEquals(
      json.obj.keys.toList,
      List(
        "schemaVersion",
        "program",
        "summary",
        "callables",
        "trustedInfrastructure",
        "diagnostics",
        "requirements",
        "success"
      )
    )
    assertEquals(json("summary")("failed").num, 1.0)
    val goal = json("callables")(0)("properties")(0)
    assertEquals(goal("source")("column").num, 12.0)
    assertEquals(goal("explicitProof").str, "greater")
    assertEquals(goal("counterexample")("x").str, "9223372036854775807")
    assertEquals(goal("message"), ujson.Null)
    assert(!json("requirements")(0)("satisfied").bool)
    val text = ReportRenderer.text(result)
    List(
      "FAILED",
      "Main(long) -> long",
      "@proof greater",
      "<input>:2:12",
      "9223372036854775807",
      "Required proofs",
      "IR lowering"
    ).foreach(expected => assert(text.contains(expected), text))
