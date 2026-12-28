import lang.ProgramDef
import lang.model.flow.{FlowExpr, FlowLiteral, FlowStmt}
import lang.model.flow.Flow.FlowBinding
import lang.model.test.{TestAssertion, TestStmt}
import lang.parser.Parser
import testsupport.TestSupport.*
import versioning.Fingerprint

class InterpolationSuite extends munit.FunSuite:
  private val prelude =
    """enum Phase
      |  Focus
      |  Break
      |struct Timer
      |  left: long
      |  name: string
      |flow pad(text: string, width: int) -> out: string
      |  out = text
      |""".stripMargin

  private def source(output: String, expression: String): String =
    s"""${prelude}flow f(n: int, l: long, s: string, p: Phase, t: Timer) -> out: $output
       |  first = n
       |  out = $expression
       |""".stripMargin

  private def body(program: ProgramDef): FlowExpr =
    program.flows.last.statements.last match
      case FlowStmt.Let(FlowBinding("out", expr, _)) => expr
      case other                                  => fail(s"Unexpected statement $other")

  private def parsed(expression: String): FlowExpr = body(unwrap(Parser.parseProgramDef(source("string", expression))))

  /** Literal text as written, and `_` for every inserted expression. */
  private def parts(expression: String): List[String] = parsed(expression) match
    case FlowExpr.Format(parts, _, _) =>
      parts.map {
        case FlowExpr.Literal(FlowLiteral.Str(text)) => text
        case _                                       => "_"
      }
    case FlowExpr.Literal(FlowLiteral.Str(text)) => List(text)
    case other                                   => fail(s"Unexpected expression $other")

  private def rejected(output: String, expression: String): String =
    val report = expectFailure(Parser.parseProgramDef(source(output, expression)))
    assertEquals(report.diagnostics.flatMap(_.source.map(_.line)).distinct, Vector(prelude.linesIterator.size + 3))
    render(report)

  test("splits an interpolated string into text and expressions"):
    assertEquals(parts("""f"{n} won""""), List("_", " won"))
    assertEquals(parts("""f"a{ n + 1 }{s}b""""), List("a", "_", "_", "b"))
    assertEquals(parts("""f"plain""""), List("plain"))
    assertEquals(parts("""f"""""), List(""))

  test("reads escapes and doubled braces as text"):
    assertEquals(parts("""f"{{{n}}} \"\n\u007b\\""""), List("{", "_", "} \"\n{\\"))
    assertEquals(parts("""f"${n}""""), List("$", "_"))

  test("keeps braces and dollar signs in plain strings"):
    assertEquals(parts(""""${n} {n} {{""""), List("${n} {n} {{"))

  test("accepts strings, brackets and conditionals inside braces"):
    assertEquals(parts("""f"[{pad("}) \" {", 3)}]""""), List("[", "_", "]"))
    assertEquals(parts("""f"{f"<{s}>"}!""""), List("_", "!"))
    assertEquals(parts("""f"{if n > 1 then "many else" else "one"}""""), List("_"))

  test("joins strings with plus"):
    assert(parsed("""s + "-" + t.name""").isInstanceOf[FlowExpr.Binary])
    unwrap(Parser.parseProgramDef(source("bool", """s + "a" == f"{s}a"""")))

  test("reports the line and reason of a wrong type or malformed string"):
    assert(rejected("string", "s + n").contains("""found string and int. Put a number into text with f"{value}""""))
    assert(!render(expectFailure(Parser.parseProgramDef(source("int", "s")))).contains("Put a number"))
    assert(rejected("string", "p + p").contains("Operator '+' supports numbers, string and lists, found Phase"))
    assert(rejected("string", """f"{p}"""").contains("""f"..." accepts numbers, bool and string in braces, found Phase"""))
    assert(rejected("string", """f"{t}"""").contains("found Timer"))
    assert(rejected("int", """f"{n}"""").contains("Expected int"))
    assert(rejected("string", """f"a } b"""").contains("Write '}}' for a closing brace"))
    assert(rejected("string", """f"a {n"""").contains("Unterminated string literal"))
    rejected("string", """f"{}"""")
    rejected("string", """f"{n:3}"""")

  test("reports an unknown function inside braces"):
    assert(render(expectFailure(Parser.parseProgramDef(source("string", """f"{missing(n)}"""")))).contains("missing"))

  test("ignores keywords and separators inside strings"):
    val program = unwrap(Parser.parseProgramDef(
      """flow f(s: string, b: bool) -> out: string
        |  a = "x := y"
        |  c =
        |    if s == " then " then "this else that"
        |    else "no"
        |  if s == f"{c} then":
        |    unused = a
        |  d =
        |    s match
        |      case "a:b": f"{a}: {c}"
        |      default: c
        |  out = d
        |
        |  test compares outside strings
        |    expect f(f"{"=="} and (", true) == "a < b"
        |""".stripMargin))
    val assertion = program.flows.last.tests.head.statements.collectFirst { case TestStmt.Expect(a, _) => a }
    assert(assertion.exists(_.isInstanceOf[TestAssertion.Compare]))

  test("reports the physical line inside brackets"):
    val report = expectFailure(Parser.parseProgramDef(
      """enum Phase
        |  Focus
        |flow g(s: string) -> out: string
        |  out = s
        |flow f(p: Phase) -> out: string
        |  out = g(
        |    f"{p}"
        |  )
        |""".stripMargin))
    assertEquals(report.diagnostics.flatMap(_.source.map(_.line)), Vector(7))

  test("infers effects and constants inside braces"):
    val program = unwrap(Parser.parseProgramDef(
      """const Limit = 5
        |builtin now() -> t: long
        |  @effects clock.read
        |flow f() -> out: string
        |  out = f"{now()} of {Limit}"
        |""".stripMargin))
    assert(program.flows.last.inferredEffects.toString.contains("clock"))

  test("ignores positions in fingerprints but not text"):
    val a = parsed("""f"{n} won"""")
    assertEquals(Fingerprint.hash(a), Fingerprint.hash(parsed("""  f"{ n } won"""")))
    assertNotEquals(Fingerprint.hash(a), Fingerprint.hash(parsed("""f"{n} lost"""")))
