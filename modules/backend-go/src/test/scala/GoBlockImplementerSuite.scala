import backend.go.GoBlockImplementer
import lang.backend.ImplementationStage
import lang.compiler.GoBlockValidator
import lang.model.BlockDef
import lang.parser.Parser
import testsupport.TestSupport.unwrap

import scala.concurrent.duration.*

class GoBlockImplementerSuite extends munit.FunSuite:
  private def block(tests: String = ""): BlockDef =
    unwrap(Parser.parseProgramDef(s"block twice(n: int) -> int\n  Double n.\n$tests\nflow Main(n: int) -> r: int\n  r = twice(n)\n"))
      .blocks.head

  private val tested = block("\n  test two\n    expect twice(2) == 4\n")

  private def read(source: String) = GoBlockImplementer.read(tested, Nil, source)
  private def rejected(source: String): String =
    val failure = read(source).left.toOption.getOrElse(fail("Expected the source to be rejected"))
    assertEquals(failure.stage, ImplementationStage.Source)
    failure.report.diagnostics.map(_.message).mkString("\n")

  test("accepts a function with or without a package clause"):
    val function = "func twice(n int32) int32 { return n * 2 }"
    for source <- List(function, s"// package notes\npackage impl\n\n$function") do
      val code = read(source).fold(f => fail(f.report.toString), _.primaryContent)
      assert(code.contains("package main\n") && !code.contains("package impl"), code)

  test("ignores declarations and package names inside literals and comments"):
    val source =
      """import "strings"
        |
        |/*
        |var x = 1
        |*/
        |func twice(n int32) int32 {
        |  text := `
        |func other() {}
        |type T int
        |`
        |  return n * int32(strings.Count(text, "func")+1) // "unclosed
        |}
        |""".stripMargin
    assert(read(source).isRight)

  test("rejects extra declarations, imports, directives and syntax errors"):
    val function = "func twice(n int32) int32 { return n * 2 }"
    assert(rejected(s"$function\nfunc helper() {}").contains("func twice, func helper"))
    assert(rejected(s"var x = 1\n$function").contains("var x"))
    assert(rejected("func other() {}").contains("named 'twice'"))
    assert(rejected(s"import \"net/http\"\n$function").contains("Unsupported imports: net/http"))
    assert(rejected(s"import \"C\"\n$function").contains("Unsupported imports: C"))
    assert(rejected(s"//go:build linux\n$function").contains("directives"))
    assert(rejected("func twice(n int32) int32 {").nonEmpty)

  test("stops an endless loop"):
    val source = "package main\n\nfunc twice(n int32) int32 { for { } }\n"
    val failure = GoBlockValidator.validate(tested, Nil, source, 1.second).left.toOption.get
    assertEquals(failure.stage, ImplementationStage.Tests)
    assert(failure.report.diagnostics.head.message.contains("did not finish"))

  test("rejects a wrong signature without tests and an early successful exit"):
    val wrong = GoBlockValidator.validate(block(), Nil, "package main\n\nfunc twice(n int64) int64 { return n }\n")
    assertEquals(wrong.left.toOption.map(_.stage), Some(ImplementationStage.Build))
    val exits = "package main\n\nimport \"os\"\n\nfunc twice(n int32) int32 { os.Exit(0); return 0 }\n"
    assertEquals(GoBlockValidator.validate(tested, Nil, exits).left.toOption.map(_.stage), Some(ImplementationStage.Tests))
