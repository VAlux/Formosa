import lang.model.FormosaType
import lang.parser.Parser
import testsupport.TestSupport.*

class EnumSuite extends munit.FunSuite:
  private val policy =
    """enum Status
      |  Waiting
      |  Done
      |flow ready(s: Status) -> ok: bool
      |  @ensures result == (s in {Waiting})
      |  ok =
      |    s match
      |      case Waiting: true
      |      case Done: false
      |""".stripMargin

  private def rejects(src: String, expected: String): Unit =
    val message = render(expectFailure(Parser.parseProgramDef(src)))
    assert(message.contains(expected), message)

  test("resolves enum ports and distinguishes qualified constants from field access"):
    val program = unwrap(
      Parser.parseProgramDef(
        policy +
          """struct Box
        |  state: Status
        |flow get(box: Box) -> value: Status
        |  value = box.state
        |  test compare
        |    expect get({state: Status.Done}) == Status.Done
        |""".stripMargin
      )
    )
    val domain = FormosaType.Finite("Status", Vector("Waiting", "Done"))
    assertEquals(program.enums, List(domain))
    assertEquals(program.flows.head.inputs.head.tpe, domain)
    assertEquals(program.structs.head.fields.head.tpe, domain)

  test("rejects invalid domains, missing decisions and ambiguous variants"):
    rejects("enum Empty", "at least one variant")
    rejects("enum X\n  One\n  One", "Duplicate variant")
    rejects(policy + "struct Status\n  code: int", "Duplicate type")
    rejects(policy + "enum Status\n  Other", "Duplicate type")
    rejects(policy.replace("  Done\n", "  Done\n  Boarding\n"), "Missing cases: Boarding")
    rejects(policy.replace("case Done", "case Waiting"), "Duplicate variant")
    rejects(policy.replace("case Done", "case Missing"), "Unknown variant")
    rejects(policy.replace("case Done", "default"), "cannot use default")
    rejects(policy.replace("case Done", "case true"), "Expected a variant")
    rejects(policy.replace("case Done: false", "case Done: Status.Done"), "Output 'ok' has type bool, found Status")
    rejects(policy.replace("case Done: false", "case Done: 0"), "Output 'ok' has type bool, found int")
    rejects(
      policy + "flow mixed(s: Status) -> out: int\n  x =\n    s match\n" +
        "      case Waiting: 1\n      case Done: true\n  out = 1",
      "Match branches must agree, found int and bool"
    )

  test("membership, calls, tests and contracts respect nominal types"):
    val both = policy + "enum Other\n  Waiting\n"
    def check(body: String) = both + "flow check(s: Status) -> ok: bool\n  ok = " + body
    rejects(check("ready(Other.Waiting)"), "Expected Status")
    rejects(check("s in {Missing}"), "Unknown variant")
    rejects(check("s in {Done, Done}"), "Duplicate variant")
    rejects(check("true in {Done}"), "enum operand")
    rejects(check("s in {}"), "Expected")
    rejects(
      check("true\n  test compare\n    expect Status.Waiting == Other.Waiting"),
      "same type, found Status and Other"
    )
    for invalid <- List(
        "s > Status.Waiting",
        "s == 0",
        "s == Other.Waiting",
        "s + s == s",
        "s in {Missing}",
        "s in {Done, Done}",
        "s == Status.Missing"
      )
    do expectFailure(Parser.parseProgramDef(both.replace("result == (s in {Waiting})", invalid)))

  test("rejects unsupported enum boundaries"):
    rejects(policy + "flow Main(s: Status) -> ok: bool\n  ok = ready(s)", "Main cannot use enum")
    rejects(policy + "block f(s: Status) -> bool\n  Check status.", "Enums are unsupported")
    rejects(policy + "struct Box\n  @derives json as encode\n  state: Status", "Enums are unsupported")
    rejects(policy.replace("  ok =", "  @proof check\n  ok ="), "AnTT")

  test("adding a variant points to the affected match in the importing flow"):
    val dir = java.nio.file.Files.createTempDirectory("formosa-enum-")
    val split = policy.indexOf("flow ready")
    val types = dir.resolve("status.fz")
    val app = dir.resolve("check.fz")
    java.nio.file.Files.writeString(types, policy.take(split))
    java.nio.file.Files.writeString(app, "@import status.fz\n" + policy.drop(split))
    unwrap(Parser.parseProgramDef(app))
    java.nio.file.Files.writeString(types, policy.take(split) + "  Boarding\n")
    val error = expectFailure(Parser.parseProgramDef(app)).diagnostics.head
    assert(error.message.contains("Boarding"))
    assertEquals(error.source.map(_.line), Some(5))
    assertEquals(error.source.flatMap(_.snippet).map(_.trim), Some("s match"))

  test("keeps enum expressions out of generated block harnesses"):
    rejects(
      policy + "block f() -> int\n  Return zero.\n  test example\n    expect Status.Done == Status.Done",
      "Enums are unsupported"
    )
