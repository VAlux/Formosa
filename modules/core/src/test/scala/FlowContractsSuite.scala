import lang.parser.Parser
import testsupport.TestSupport.*

import java.nio.file.{Files, Path}

class FlowContractsSuite extends munit.FunSuite:
  private val induction = Files.readString(Path.of("examples/verified-induction.fz"))

  test("annotated loops and recursive contracts require well-scoped measures"):
    for (from, to) <- List(
      "@decreases n" -> "@decreases n > 0",
      "@decreases n" -> "@decreases n\n  @decreases n",
      "@decreases n" -> "@decreases result",
      "countdown(previous(n))" -> "0",
      "@decreases i" -> "",
      "@invariant i >= 0" -> "@invariant i + 1",
      "@invariant i <= n" -> "@invariant missing == n",
      "@decreases i" -> "@decreases x"
    ) do assert(Parser.parseProgramDef(induction.replace(from, to)).isLeft, to)

  test("proof requests name a single preceding flow postcondition and retain its location"):
    val explicit = "flow Main(x: int) -> r: int\n  @ensures result == x\n  @proof copy\n  r = x"
    val flow = unwrap(Parser.parseProgramDef(explicit)).flows.head
    assertEquals(flow.contract.ensures.head.proof.map(_.name), Some("copy"))
    assert(flow.show().contains("@proof copy"))
    for bad <- List(
      explicit.replace("@ensures", "@requires"),
      explicit.replace("@proof copy", "@proof copy\n  @proof extra"),
      explicit.replace("copy", "../../other"),
      "block b() -> int\n  @ensures true\n  @proof copy\n  Return 1."
    ) do assert(Parser.parseProgramDef(bad).isLeft, bad)

  test("field names and fixed contract indices are validated after struct resolution"):
    val src = Files.readString(Path.of("examples/verified-projections.fz"))
    for bad <- List(src.replace("point.x", "point.z"), src.replace("values[0]", "values[2]")) do
      assert(Parser.parseProgramDef(bad).isLeft)
