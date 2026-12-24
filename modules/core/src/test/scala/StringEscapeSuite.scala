import lang.model.flow.{FlowExpr, FlowLiteral, FlowStmt}
import lang.parser.Parser
import testsupport.TestSupport.*

class StringEscapeSuite extends munit.FunSuite:

  private def parse(literal: String) =
    Parser.parseProgramDef(s"flow text() -> s: string\n  first = \"ok\"\n  s = \"$literal\"\n")

  private def value(literal: String): String =
    unwrap(parse(literal)).flows.head.statements.last match
      case FlowStmt.Let(binding) =>
        binding.expr match
          case FlowExpr.Literal(FlowLiteral.Str(text)) => text
          case other                                   => fail(s"unexpected $other")
      case other => fail(s"unexpected $other")

  test("decodes control characters and Unicode escapes"):
    assertEquals(value("""a\n\r\t\"\\"""), "a\n\r\t\"\\")
    assertEquals(value("\\u001b[31m"), "\u001b[31m")
    assertEquals(value("\\u00e9abc"), "\u00e9abc")
    assertEquals(value("\\ud83d\\ude00"), "\ud83d\ude00")

  test("an escaped backslash keeps the following letter"):
    assertEquals(value("\\\\u001b \\\\q"), "\\u001b \\q")

  test("rejects unknown, short and incomplete escapes at their line"):
    val cases = List(
      "\\q" -> "Unknown string escape '\\q'",
      "\\u12" -> "four hexadecimal digits",
      "\\ud83d" -> "complete characters"
    )
    cases.foreach { (literal, message) =>
      val report = expectFailure(parse(literal))
      assert(render(report).contains(message), render(report))
      assertEquals(report.diagnostics.head.source.map(_.line), Some(3))
    }
