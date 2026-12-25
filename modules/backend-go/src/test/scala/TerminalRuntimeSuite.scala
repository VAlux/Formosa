import lang.compiler.{Linker, LinkerContext}
import lang.parser.Parser
import testsupport.TestSupport.*

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.concurrent.TimeUnit

class TerminalRuntimeSuite extends munit.FunSuite:

  private def link(source: String): Path =
    val dir = Files.createTempDirectory("formosa-terminal-")
    val main = dir.resolve("main.fz")
    Files.writeString(main, source)
    val program = unwrap(Parser.parseProgramDef(main))
    val result = unwrap(Linker().link(
      LinkerContext(
        flow = program.orderedFlows.find(_.name == "Main").get,
        blockDefs = Map.empty,
        builtinDefs = program.builtins.map(b => b.name -> b).toMap,
        blockArtifacts = Map.empty,
        allFlows = Map.empty,
        structs = program.structs,
        enums = program.enums,
        outputDir = dir,
        artifactName = "main"
      )
    ))
    assert(result.success, clues(result.stderr, result.stdout))
    dir.resolve("main")

  /** Runs a program on a pseudo-terminal, with standard input open and idle. */
  private def runOnTerminal(binary: Path): String = runOnTerminal(binary.toString)

  private def runOnTerminal(shellCommand: String): String =
    val mac = sys.props("os.name").toLowerCase.contains("mac")
    val command =
      if mac then Seq("script", "-q", "/dev/null", "sh", "-c", shellCommand)
      else Seq("script", "-qec", shellCommand, "/dev/null")
    val out = Files.createTempFile("formosa-terminal-", ".txt")
    val process = ProcessBuilder(command*).redirectErrorStream(true).redirectOutput(out.toFile).start()
    val finished = process.waitFor(20, TimeUnit.SECONDS)
    if !finished then process.destroyForcibly()
    assert(finished, "program did not finish")
    String(Files.readAllBytes(out), UTF_8)

  test("raw mode delivers long writes in full and readKey still times out"):
    val binary = link(
      s"""@import std/runtime/terminal.fz
         |
         |flow Main() -> unit
         |  terminalEnableRaw()
         |  key = readKey(50)
         |  terminalWrite("${"x" * 20000}")
         |  key match
         |    case -1: terminalWrite("[timeout]")
         |    default: terminalWrite("[key]")
         |  terminalRestore()
         |""".stripMargin
    )
    val output = runOnTerminal(binary)
    assertEquals(output.count(_ == 'x'), 20000)
    assert(output.contains("[timeout]"), output.takeRight(80))

  test("terminalSize reports the window and fails without a terminal"):
    val binary = link(
      """@import std/runtime/terminal.fz
        |
        |flow Main() -> unit
        |  size = terminalSize()
        |  size.ok match
        |    case true: printLine("terminal")
        |    default: printLine("no terminal")
        |  size.rows match
        |    case 31: printLine("31 rows")
        |  size.cols match
        |    case 97: printLine("97 columns")
        |""".stripMargin
    )
    val output = runOnTerminal(s"stty rows 31 cols 97; $binary; $binary < /dev/null")
    assertEquals(output.linesIterator.map(_.trim).filter(_.nonEmpty).toList,
      List("terminal", "31 rows", "97 columns", "no terminal"), output)

  test("a termination signal restores the terminal and leaves the full-screen view"):
    val binary = link(
      """@import std/runtime/terminal.fz
        |
        |flow Main() -> unit
        |  terminalEnableRaw()
        |  terminalWrite("\u001b[?1049h")
        |  printLine("ready")
        |  _ = readKey(15000)
        |  printLine("not stopped")
        |""".stripMargin
    )
    // Compare the modes that raw input changes. macOS also reports a transient pendin flag.
    val output = runOnTerminal(
      s"$binary < /dev/tty & pid=$$!; " +
        "for i in $(seq 100); do stty -a | grep -q -e -icanon && break; sleep 0.1; done; sleep 0.3; " +
        "stty -a | grep -q -e -icanon && echo raw; " +
        "kill -TERM $pid; wait $pid; echo code $?; " +
        "stty -a | grep -q ' echo ' && ! stty -a | grep -q -e -icanon && echo restored"
    )
    assert(output.contains("ready") && output.contains("raw"), output)
    assert(!output.contains("not stopped"), output)
    assert(output.contains("\u001b[?25h\u001b[?1049l"), output)
    assert(output.contains("code 143"), output)
    assert(output.contains("restored"), output)

  test("an index out of range reports the source line and restores the terminal"):
    val binary = link(
      """@import std/runtime/terminal.fz
        |
        |flow Main(i: int) -> unit
        |  terminalEnableRaw()
        |  terminalWrite("\u001b[?1049h")
        |  xs = [1, 2]
        |  xs[i] match
        |    case 1: printLine("first")
        |    default: printLine("other")
        |  terminalRestore()
        |""".stripMargin
    )
    val output = runOnTerminal(
      s"$binary 2; echo code $$?; stty -a | grep -q ' echo ' && ! stty -a | grep -q -e -icanon && echo restored"
    )
    assert(output.contains("main.fz:7: index 2 is out of range for an array of length 2"), output)
    assert(!output.contains("goroutine"), output)
    assert(output.contains("\u001b[?25h\u001b[?1049l"), output)
    assert(output.contains("code 2"), output)
    assert(output.contains("restored"), output)
