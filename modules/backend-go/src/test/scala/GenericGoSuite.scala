import _root_.backend.go.GoBackend
import entrypoint.Core
import lang.compiler.TestRunner
import lang.parser.Parser
import testsupport.TestSupport.*

import java.nio.file.{Files, Path}

/** Generic code runs the same as concrete code. */
class GenericGoSuite extends munit.FunSuite:
  private def run(files: (String, String)*)(using munit.Location): Unit =
    val dir = Files.createTempDirectory("formosa-generic-")
    files.foreach((name, text) => Files.writeString(dir.resolve(name), text.stripMargin))
    val main: Path = dir.resolve(files.head._1)
    unwrap(TestRunner.run(Core(GoBackend))(unwrap(Parser.parseProgramDef(main))))

  test("builds, compares and encodes generic structs"):
    run("main.fz" ->
      """struct Pair<A, B>
        |  first: A
        |  second: B
        |
        |struct Labeled
        |  @derives json as encode, decode
        |  label: string
        |  size: Pair<int, string>
        |
        |flow pair(n: int) -> out: Pair<Pair<int, int>, list<string>>
        |  out = {first: {first: n, second: 2}, second: ["a", f"{n}"]}
        |
        |  test compares nested values
        |    expect pair(1) == {first: {first: 1, second: 2}, second: ["a", "1"]}
        |    expect pair(1) != pair(2)
        |    p = {first: 1, second: "x"}
        |    expect list<Pair<int, string>>[p] == [{first: 1, second: "x"}]
        |    expect {p with second: "y"} == {first: 1, second: "y"}
        |
        |flow text(value: Labeled) -> out: string
        |  out = encode(value)
        |
        |  test keeps its shape in json
        |    value: Labeled = {label: "a", size: {first: 3, second: "b"}}
        |    expect text(value) == "{\"label\":\"a\",\"size\":{\"first\":3,\"second\":\"b\"}}"
        |    expect decode(text(value)).value == value
        |""")
