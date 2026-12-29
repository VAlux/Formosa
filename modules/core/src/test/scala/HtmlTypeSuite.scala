import lang.parser.Parser
import testsupport.TestSupport.*

import java.nio.file.Files

class HtmlTypeSuite extends munit.FunSuite:
  private def load(source: String) =
    val file = Files.createTempFile("formosa-html-", ".fz")
    Files.writeString(file, "@import std/foundation.fz\n" + source.stripMargin)
    Parser.parseProgramDef(file)

  private def rejects(source: String, message: String)(using munit.Location): Unit =
    val error = render(expectFailure(load(source)))
    assert(error.contains(message), error)

  test("html and string convert only through named functions"):
    unwrap(load(
      """flow page(text: string) -> out: html
        |  out = trustedHtml(text)
        |
        |flow raw(page: html) -> out: string
        |  out = htmlText(page)
        |"""
    ))
    rejects("flow page(text: string) -> out: html\n  out = text", "trustedHtml")
    rejects("flow raw(page: html) -> out: string\n  out = page", "htmlText")
    rejects("flow raw(page: html) -> out: string\n  out = f\"{page}\"", "htmlText")

  test("html fits lists, struct fields and comparisons"):
    unwrap(load(
      """struct Card
        |  title: string
        |  body: html
        |
        |flow rows(card: Card) -> out: list<html>
        |  out = if card.body == trustedHtml("") then list<html>[] else [card.body]
        |"""
    ))

  test("Main and JSON codecs can't create html"):
    rejects("flow Main(page: html) -> out: html\n  out = page", "Main can't take html")
    rejects(
      "struct Card\n  @derives json as cardJson, readCard\n  rows: list<html>\n\nflow x() -> n: int\n  n = 1",
      "html"
    )
    rejects(
      "struct Inner\n  body: html\n\nstruct Card\n  @derives json as cardJson\n  inner: Inner\n\nflow x() -> n: int\n  n = 1",
      "html"
    )

  test("html is reserved as a type name"):
    rejects("enum html\n  A\n\nflow x() -> n: int\n  n = 1", "conflicts with a builtin type")
    rejects("struct html\n  a: int\n\nflow x() -> n: int\n  n = 1", "conflicts with a builtin type")

  test("httpSendHtml takes html"):
    val send = (value: String) =>
      s"@import std/runtime/http.fz\n\nflow reply(conn: int, text: string) -> unit\n  httpSendHtml(conn, 200, $value)"
    unwrap(load(send("trustedHtml(text)")))
    rejects(send("text"), "Expected html")
