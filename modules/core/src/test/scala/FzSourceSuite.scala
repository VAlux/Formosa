import lang.model.{AssetContentType, BlockKind}
import lang.parser.Parser
import testsupport.TestSupport.*
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using

class FzSourceSuite extends munit.FunSuite:
  test("all distributed examples and stdlib modules parse with their imports"):
    for root <- List("examples", "modules/core/src/main/resources/stdlib") do
      Using.resource(Files.walk(Path.of(root))) { paths =>
        val files = paths.iterator.asScala.filter(p => Files.isRegularFile(p)).toList
        assert(files.exists(_.toString.endsWith(".fz")), root)
        files.filter(_.toString.endsWith(".fz")).foreach { path =>
          Parser.parseProgramDef(path).left.foreach(report => fail(s"$path\n${render(report)}"))
        }
      }

  test("comments and CRLF preserve test ownership, source lines and prompt text without a final newline"):
    val src =
      """// Title
        |block one() -> int
        |  Return one.
        |  // literal description
        |    test is text at this depth
        |  test returns one
        |    // setup
        |    n = one()
        |    expect n == 1
        |
        |flow Main() -> result: int
        |  // local binding
        |  test = one()
        |  result = test""".stripMargin.replace("\n", "\r\n")
    val p = unwrap(Parser.parseProgramDef(src))
    assertEquals(p.blocks.head.description, "Return one. // literal description test is text at this depth")
    assertEquals(p.sources.tests("one" -> "returns one").line, 6)
    assertEquals(p.sources.flows("Main").line, 11)
    assertEquals(p.flows.head.statements.size, 2)

  test("literal assets preserve whitespace, comments and lines that look like declarations"):
    val content = "// literal\nflow Main() -> int\n\n  test case\n@path text\n\tend\n"
    val src = "static asset script()\n  @content-type text/javascript\n" +
      content.linesIterator.map("  " + _).mkString("\n")
    val asset = unwrap(Parser.parseProgramDef(src)).blocks.head
    assertEquals(asset.kind, BlockKind.StaticAsset(AssetContentType.JavaScript, "", content))

  test("rejects Markdown, stray prose, malformed declarations, directives and indentation"):
    List(
      "### old() -> int\nReturns one.",
      "Title\nblock a() -> int\n  One.",
      "block a() -> int extra\n  One.",
      "block missing() -> int",
      "struct A\n  - field: int",
      "block a() -> int\n  One.\n  @effects random",
      "flow Main() -> result: int\n  - result = 1",
      "flow Main() -> result: int\n  prose\n  result = 1",
      "flow Main() -> result: int\n\tresult = 1",
      "flow Main() -> result: int\n    result = 1",
      "flow Main() -> result: int\n  while true:\n      result = 1",
      "block a() -> int\n  One.\n  test empty",
      "block a() -> int\n  One.\n  test case\n  expect true",
      "@import std/foundation.md"
    ).foreach(src => assert(Parser.parseProgramDef(src).isLeft, src))

  test("reports a syntax error on the failing test line in an imported file"):
    val dir = Files.createTempDirectory("formosa-fz-")
    val lib = dir.resolve("lib.fz")
    Files.writeString(lib, "block one() -> int\n  One.\n  test value\n    n = one()\n    expect n ==\n")
    val main = Files.writeString(dir.resolve("main.fz"), "@import lib.fz")
    val report = expectFailure(Parser.parseProgramDef(main))
    val ref = report.diagnostics.head.source.get
    assertEquals(ref.path, lib.toAbsolutePath.toString)
    assertEquals(ref.line, 5)
