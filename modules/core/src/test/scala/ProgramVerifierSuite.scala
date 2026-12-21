import lang.*
import lang.parser.Parser
import lang.verification.*
import lang.verification.VerificationResult.*
import testsupport.TestSupport.*
import java.nio.file.Files

class ProgramVerifierSuite extends munit.FunSuite:
  private def program(src: String) = unwrap(Parser.parseProgramDef(src))

  private def fixed(result: VerificationResult): Verifier = new Verifier:
    def verify(condition: VerificationCondition) = Right(result)

  test("focused verification selects only a flow with guarantees"):
    val parsed = program(
      """flow helper() -> x: int
        |  x = 3
        |flow Main() -> y: int
        |  @ensures result == 3
        |  y = helper()""".stripMargin
    )
    assert(ProgramVerifier.verify(parsed, fixed(Proven), Some("missing")).isLeft)
    assert(ProgramVerifier.verify(parsed, fixed(Proven), Some("helper")).isLeft)
    assert(ProgramVerifier.verify(program("flow F() -> y: int\n  y = 2"), fixed(Proven)).isLeft)
    val report = unwrap(ProgramVerifier.verify(parsed, fixed(Proven), Some("Main")))
    assertEquals(report.flows.map(_.name), List("Main"))
    assertEquals(report.assumedBlocks, Nil)

  test("unknown and unsupported outcomes never become successful proofs or unreachable branches"):
    val parsed = program("flow F(b: bool) -> r: bool\n  @ensures result == b\n  r = if b then true else false")
    for result <- List(Unknown("timeout"), Unsupported("feature")) do
      val report = expectFailure(ProgramVerifier.verify(parsed, fixed(result)))
      assertEquals(report.diagnostics.head.domain, DiagnosticDomain.verification)
      assert(render(report).contains("branch reachability"))

  test("rejects unsupported types, missing block contracts, loops and malformed ordered flows"):
    List(
      "flow F(x: string) -> r: int\n  @ensures true\n  r = 1" -> "type string",
      "block b() -> int\n  Return zero.\nflow F() -> r: int\n  @ensures true\n  r = b()" -> "lacks @ensures",
      "flow F() -> r: int\n  @ensures true\n  r = loop (i = 0):\n    yield i" -> "loops",
      "flow F() -> r: int\n  @ensures true\n  x = 1" -> "missing output",
      "flow F() -> r: bool\n  @ensures true\n  r = 1" -> "requires bool",
      "flow F() -> r: int\n  @ensures true\n  r = unknown" -> "unknown variable"
    ).foreach { (src, message) =>
      val report = expectFailure(ProgramVerifier.verify(program(src), fixed(Proven)))
      assert(render(report).contains(message), render(report))
    }

  test("reports recursion and reachable generated callables explicitly"):
    val recursive = "flow again(x: int) -> y: int\n  @ensures result == x\n  y = again(x)"
    assert(render(expectFailure(Parser.parseProgramDef(recursive))).contains("Recursive calls"))
    val dir = Files.createTempDirectory("formosa-asset-contract-")
    val asset = dir.resolve("page.html")
    val main = dir.resolve("main.fz")
    try
      Files.writeString(asset, "<p>Page</p>")
      Files.writeString(
        main,
        """@asset page.html as page
          |flow Main() -> y: int
          |  @ensures result == 1
          |  _ = page()
          |  y = 1""".stripMargin
      )
      val generated = unwrap(Parser.parseProgramDef(main))
      val report = expectFailure(ProgramVerifier.verify(generated, fixed(Proven)))
      assert(render(report).contains("generated callable"), render(report))
    finally List(main, asset, dir).foreach(Files.deleteIfExists)
