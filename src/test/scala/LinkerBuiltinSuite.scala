import lang.Parser
import lang.compiler.{Linker, LinkerContext}

import java.nio.file.Files
import scala.sys.process.Process

class LinkerBuiltinSuite extends munit.FunSuite:

  private def linkProgram(src: String, providerSelections: Map[String, String]) =
    val program = Parser.parseProgramDef(src)
    val outputDir = Files.createTempDirectory("formosa-linker-builtin-")
    val result = Linker().link(
      LinkerContext(
        flow = program.orderedFlows.find(_.name == "Main").get,
        blockDefs = Map.empty,
        builtinDefs = program.builtins.map(b => b.name -> b).toMap,
        blockSources = Map.empty,
        allFlows = Map.empty,
        providerSelections = providerSelections,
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
        |@provider random
        |Returns a pseudo-random integer.
        |
        |### Flow: Main() -> result: int
        |result = randomInt()
        |""".stripMargin,
      Map("random" -> "libc")
    )

    assert(result.succeeded, clues(result.stderr, result.stdout))
    assert(result.succeeded)

  test("fails linking when the selected provider implementation is missing"):
    intercept[RuntimeException] {
      linkProgram(
        """### Builtin: randomInt() -> result: int
          |@effects random
          |@provider random
          |Returns a pseudo-random integer.
          |
          |### Flow: Main() -> result: int
          |result = randomInt()
          |""".stripMargin,
        Map("random" -> "missing")
      )
    }

  test("effect-driven unit Main runs without synthetic output"):
    val (outputDir, result) = linkProgram(
      """### Builtin: sleepMs(ms: int) -> unit
        |@effects time.sleep
        |@provider time
        |Sleeps for the requested number of milliseconds.
        |
        |### Flow: Main() -> unit
        |_ = sleepMs(1)
        |""".stripMargin,
      Map("time" -> "posix")
    )

    assert(result.succeeded, clues(result.stderr, result.stdout))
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
        |""".stripMargin,
      Map.empty
    )

    assert(result.succeeded, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "")

  test("links and runs mutable-looking while sugar in Main"):
    val (outputDir, result) = linkProgram(
      """### Flow: Main() -> unit
        |var done = false
        |while done:
        |  done := false
        |""".stripMargin,
      Map.empty
    )

    assert(result.succeeded, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "")

  test("links and runs a terminal-backed flow"):
    val (outputDir, result) = linkProgram(
      """### Builtin: terminalEnableRaw() -> unit
        |@effects terminal.raw
        |@provider terminal
        |Enters raw terminal mode when stdin is a terminal.
        |
        |### Builtin: terminalRestore() -> unit
        |@effects terminal.raw
        |@provider terminal
        |Restores terminal mode when raw mode was enabled.
        |
        |### Builtin: readKey(timeoutMs: int) -> result: int
        |@effects terminal.read
        |@provider terminal
        |Reads one keypress or returns -1 on timeout.
        |
        |### Flow: Main() -> unit
        |_ = terminalEnableRaw()
        |_ = readKey(0)
        |_ = terminalRestore()
        |""".stripMargin,
      Map("terminal" -> "posix")
    )

    assert(result.succeeded, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "")

  test("links and runs array literals and indexing in Main"):
    val (outputDir, result) = linkProgram(
      """### Flow: Main() -> result: int
        |values = [4, 5, 6]
        |result = values[1]
        |""".stripMargin,
      Map.empty
    )

    assert(result.succeeded, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "5\n")
