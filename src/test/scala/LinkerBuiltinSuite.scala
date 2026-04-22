import lang.compiler.{Linker, LinkerContext}
import lang.parser.Parser
import runtime.ProviderSelector

import java.nio.file.Files
import scala.sys.process.Process

class LinkerBuiltinSuite extends munit.FunSuite:

  private def linkProgram(src: String) =
    val program = Parser.parseProgramDef(src)
    val outputDir = Files.createTempDirectory("formosa-linker-builtin-")
    val result = Linker().link(
      LinkerContext(
        flow = program.orderedFlows.find(_.name == "Main").get,
        blockDefs = Map.empty,
        builtinDefs = program.builtins.map(b => b.name -> b).toMap,
        blockSources = Map.empty,
        allFlows = Map.empty,
        structs = program.structs,
        outputDir = outputDir,
        binaryName = "main"
      )
    )
    (outputDir, result)

  test("links a program that uses a runtime-backed builtin"):
    val (_, result) = linkProgram(
      """### Builtin: randomInt() -> result: int
        |@effects random
        |Returns a pseudo-random integer.
        |
        |### Flow: Main() -> result: int
        |result = randomInt()
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    assert(result.success)

  test("resolves bundled defaults for POSIX hosts"):
    assertEquals(ProviderSelector.implementationFor("time", "Linux"), "posix")
    assertEquals(ProviderSelector.implementationFor("terminal", "Mac OS X"), "posix")
    assertEquals(ProviderSelector.implementationFor("http", "Linux"), "posix")
    assertEquals(ProviderSelector.implementationFor("random", "Mac OS X"), "libc")

  test("fails provider resolution on unsupported host OS"):
    val error = intercept[RuntimeException] {
      ProviderSelector.implementationFor("http", "Windows 11")
    }

    assert(error.getMessage.contains("No bundled provider available for host OS 'Windows'"))

  test("effect-driven unit Main runs without synthetic output"):
    val (outputDir, result) = linkProgram(
      """### Builtin: sleepMs(ms: int) -> unit
        |@effects time.sleep
        |Sleeps for the requested number of milliseconds.
        |
        |### Flow: Main() -> unit
        |_ = sleepMs(1)
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "")

  test("links and runs a structured loop in Main"):
    val (outputDir, result) = linkProgram(
      """### Flow: Main() -> unit
        |_ =
        |  loop (i = 0):
        |    if true then
        |      yield unit
        |    else
        |      recur(i)
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "")

  test("links and runs mutable-looking while sugar in Main"):
    val (outputDir, result) = linkProgram(
      """### Flow: Main() -> unit
        |var done = false
        |while done:
        |  done := false
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "")

  test("links and runs a terminal-backed flow"):
    val (outputDir, result) = linkProgram(
      """### Builtin: terminalEnableRaw() -> unit
        |@effects terminal.raw
        |Enters raw terminal mode when stdin is a terminal.
        |
        |### Builtin: terminalRestore() -> unit
        |@effects terminal.raw
        |Restores terminal mode when raw mode was enabled.
        |
        |### Builtin: readKey(timeoutMs: int) -> result: int
        |@effects terminal.read
        |Reads one keypress or returns -1 on timeout.
        |
        |### Flow: Main() -> unit
        |_ = terminalEnableRaw()
        |_ = readKey(0)
        |_ = terminalRestore()
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "")

  test("links and runs a minimal http provider sketch"):
    val (outputDir, result) = linkProgram(
      """### Builtin: httpListen(port: int) -> server: int
        |@effects http.listen
        |Starts a blocking TCP listener on the given port and returns a server handle.
        |
        |### Builtin: httpClose(conn: int) -> unit
        |@effects http.close
        |Closes a connection or server handle.
        |
        |### Flow: Main() -> unit
        |server = httpListen(0)
        |_ = httpClose(server)
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "")

  test("links and runs array literals and indexing in Main"):
    val (outputDir, result) = linkProgram(
      """### Flow: Main() -> result: int
        |values = [4, 5, 6]
        |result = values[1]
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "5\n")
