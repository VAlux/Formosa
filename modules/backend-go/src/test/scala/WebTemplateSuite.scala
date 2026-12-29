import _root_.backend.go.GoBackend
import entrypoint.Core
import lang.compiler.{Builder, TestRunner}
import lang.parser.Parser
import testsupport.TestSupport.*

import java.nio.file.{Files, Path}
import scala.sys.process.Process

/** Builds and runs programs that render HTML. */
class WebTemplateSuite extends munit.FunSuite:
  private def project(source: String, files: (String, String)*): Path =
    val dir = Files.createTempDirectory("formosa-web-")
    files.foreach((name, content) => Files.writeString(dir.resolve(name), content))
    Files.writeString(dir.resolve("main.fz"), source.stripMargin)
    dir

  /** Moves the binary to an empty directory first, so it can only use what is inside it. */
  private def run(source: String, files: (String, String)*)(args: String*): String =
    val dir = project(source, files*)
    unwrap(Builder.build(Core(GoBackend, dir))(unwrap(Parser.parseProgramDef(dir.resolve("main.fz")))))
    val binary = Files.createTempDirectory("formosa-web-moved-").resolve("app")
    Files.move(dir.resolve("build/go/main"), binary)
    Process(binary.toString +: args).!!.stripLineEnd

  private def check(source: String, files: (String, String)*): Unit =
    val dir = project(source, files*)
    unwrap(TestRunner.run(Core(GoBackend, dir))(unwrap(Parser.parseProgramDef(dir.resolve("main.fz")))))

  test("html values keep their text through structs, lists and output"):
    val source =
      """@import std/foundation.fz
        |
        |struct Card
        |  body: html
        |
        |flow pick(cards: list<Card>) -> out: html
        |  out = cards[0].body
        |
        |  test compares html
        |    expect pick([{body: trustedHtml("<b>")}]) == trustedHtml("<b>")
        |    expect htmlText(pick([{body: trustedHtml("<b>")}])) == "<b>"
        |
        |flow Main(text: string) -> out: html
        |  out = pick([{body: trustedHtml(text)}])
        |"""
    check(source)
    assertEquals(run(source)("<p>"), "<p>")
