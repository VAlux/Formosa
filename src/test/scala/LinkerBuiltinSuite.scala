import lang.compiler.{Linker, LinkerContext}
import lang.parser.Parser
import lang.source.SourceTemplateEngine
import runtime.ProviderSelector
import testsupport.TestSupport.*

import java.nio.file.{Files, Path}
import scala.sys.process.Process

class LinkerBuiltinSuite extends munit.FunSuite:

  private def linkProgram(src: String) =
    val program = unwrap(Parser.parseProgramDef(src))
    val outputDir = Files.createTempDirectory("formosa-linker-builtin-")
    val result = unwrap(Linker().link(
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
    ))
    (outputDir, result)

  private def linkImportedProgram(src: String) =
    val dir = Files.createTempDirectory("formosa-linker-imported-")
    val main = dir.resolve("main.md")
    Files.writeString(main, src)
    val program = unwrap(Parser.parseProgramDef(main))
    val outputDir = Files.createTempDirectory("formosa-linker-builtin-")
    val result = unwrap(Linker().link(
      LinkerContext(
        flow = program.orderedFlows.find(_.name == "Main").get,
        blockDefs = program.blocks.map(block => block.name -> block).toMap,
        builtinDefs = program.builtins.map(b => b.name -> b).toMap,
        blockSources = Map.empty,
        allFlows = program.orderedFlows.filterNot(_.name == "Main").map(flow => flow.name -> flow).toMap,
        structs = program.structs,
        outputDir = outputDir,
        binaryName = "main"
      )
    ))
    (outputDir, result)

  private def runBinary(outputDir: Path, args: String*): String =
    Process(outputDir.resolve("main").toString +: args.toList).!!.trim

  private def linkFileProgram(main: Path) =
    val program = unwrap(Parser.parseProgramDef(main))
    val outputDir = Files.createTempDirectory("formosa-linker-web-")
    val result = unwrap(Linker().link(
      LinkerContext(
        flow = program.orderedFlows.find(_.name == "Main").get,
        blockDefs = Map.empty,
        builtinDefs = program.builtins.map(b => b.name -> b).toMap,
        generatedDefs = program.generatedCallables.map(g => g.name -> g).toMap,
        blockSources = Map.empty,
        allFlows = program.orderedFlows.filterNot(_.name == "Main").map(flow => flow.name -> flow).toMap,
        structs = program.structs,
        outputDir = outputDir,
        binaryName = "main"
      )
    ))
    assert(result.success, clues(result.stderr, result.stdout))
    outputDir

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

  test("linker strips cached block typedef echoes before including shared types header"):
    val program = unwrap(Parser.parseProgramDef(
      """## Struct: AppText
        |- appName: string
        |
        |### Effect: printBanner(text: AppText, port: int)
        |@effects terminal.write
        |Prints a banner.
        |
        |### Flow: Main() -> unit
        |@effects terminal.write
        |text = {"appName": "Flight Control"}
        |_ = printBanner(text, 8080)
        |""".stripMargin
    ))
    val outputDir = Files.createTempDirectory("formosa-linker-typedef-echo-")
    val typedefs = SourceTemplateEngine.renderStructTypedefs(program.structs)
    val badCachedSource =
      s"""#include <stdint.h>
         |#include <stdio.h>
         |#include <stdlib.h>
         |$typedefs
         |#include "types.h"
         |#include <stdio.h>
         |typedef struct {
         |  const char* appName;
         |} AppText;
         |
         |void printBanner(AppText text, int32_t port) {
         |  char* marker = malloc(1);
         |  free(marker);
         |  printf("%s %d\\n", text.appName, port);
         |}
         |""".stripMargin

    val result = unwrap(Linker().link(
      LinkerContext(
        flow = program.orderedFlows.find(_.name == "Main").get,
        blockDefs = program.blocks.map(block => block.name -> block).toMap,
        builtinDefs = Map.empty,
        blockSources = Map("printBanner" -> badCachedSource),
        allFlows = Map.empty,
        structs = program.structs,
        outputDir = outputDir,
        binaryName = "main"
      )
    ))

    assert(result.success, clues(result.stderr, result.stdout))
    assertEquals(runBinary(outputDir), "Flight Control 8080")

  test("links generated asset callables"):
    val dir = Files.createTempDirectory("formosa-web-asset-")
    Files.createDirectories(dir.resolve("web"))
    Files.writeString(dir.resolve("web/app.css"), "body { color: red; }\n")
    val main = dir.resolve("main.md")
    Files.writeString(
      main,
      """@asset web/app.css as appCss
        |
        |### Flow: Main() -> body: string
        |body = appCss()
        |""".stripMargin
    )

    val outputDir = linkFileProgram(main)
    assertEquals(runBinary(outputDir), "body { color: red; }")

  test("links parameterized assets with HTML escaping and JSON insertion"):
    val dir = Files.createTempDirectory("formosa-web-template-")
    Files.createDirectories(dir.resolve("web"))
    Files.writeString(dir.resolve("web/index.html"), "<h1>{{ model.title }}</h1><script>seed={{ json model }}</script>")
    val main = dir.resolve("main.md")
    Files.writeString(
      main,
      """@asset web/index.html as renderIndex(model: PageModel)
        |
        |## Struct: PageModel
        |- title: string
        |- count: int
        |
        |### Flow: Main() -> body: string
        |model = {"title": "A & B", "count": 7}
        |body = renderIndex(model)
        |""".stripMargin
    )

    val outputDir = linkFileProgram(main)
    val output = runBinary(outputDir)
    assert(output.contains("<h1>A &amp; B</h1>"), output)
    assert(output.contains("""seed={"title":"A & B","count":7}"""), output)

  test("links derived JSON encoder for structs"):
    val dir = Files.createTempDirectory("formosa-web-to-json-")
    val main = dir.resolve("main.md")
    Files.writeString(
      main,
      """## Struct: PageModel
        |@derives json as pageModelToJson
        |- title: string
        |- count: int
        |
        |### Flow: Main() -> body: string
        |model = {"title": "Quote \" here", "count": 7}
        |body = pageModelToJson(model)
        |""".stripMargin
    )

    val program = unwrap(Parser.parseProgramDef(main))
    assert(!program.structs.exists(_.name == "PageModelJsonResult"))
    val outputDir = linkFileProgram(main)
    assertEquals(runBinary(outputDir), """{"title":"Quote \" here","count":7}""")

  test("links derived JSON decoder with validation"):
    val dir = Files.createTempDirectory("formosa-json-decode-")
    val main = dir.resolve("main.md")
    Files.writeString(
      main,
      """## Struct: Counts
        |- items: [int: 2]
        |
        |## Struct: PageModel
        |@derives json as pageModelToJson, pageModelFromJson
        |- title: string
        |- count: int
        |- flags: [bool: 2]
        |- nested: Counts
        |
        |### Flow: Main() -> body: string
        |decoded = pageModelFromJson("{\"title\":\"A\",\"count\":7,\"flags\":[true,false],\"nested\":{\"items\":[3,4]},\"extra\":1}")
        |body = if decoded.ok then pageModelToJson(decoded.value) else decoded.error
        |""".stripMargin
    )

    val outputDir = linkFileProgram(main)
    assertEquals(runBinary(outputDir), """{"title":"A","count":7,"flags":[true,false],"nested":{"items":[3,4]}}""")

  test("derived JSON decoder reports shape errors"):
    val dir = Files.createTempDirectory("formosa-json-decode-error-")
    val main = dir.resolve("main.md")
    Files.writeString(
      main,
      """## Struct: PageModel
        |@derives json as pageModelToJson, pageModelFromJson
        |- title: string
        |- count: int
        |
        |### Flow: Main() -> body: string
        |decoded = pageModelFromJson("{\"title\":\"A\"}")
        |body = if decoded.ok then pageModelToJson(decoded.value) else decoded.error
        |""".stripMargin
    )

    val outputDir = linkFileProgram(main)
    assert(runBinary(outputDir).contains("missing field 'count'"))

  test("toJson is unresolved without a user-defined callable"):
    val report = expectFailure(
      Parser.parseProgramDef(
        """## Struct: PageModel
          |- title: string
          |
          |### Flow: Main() -> body: string
          |model = {"title": "A"}
          |body = toJson(model)
          |""".stripMargin
      )
    )

    assert(report.diagnostics.exists(_.message.contains("Unknown block, builtin, generated callable, or flow 'toJson'")))

  test("resolves bundled defaults for POSIX hosts"):
    assertEquals(ProviderSelector.implementationFor("time", "Linux"), "posix")
    assertEquals(ProviderSelector.implementationFor("terminal", "Mac OS X"), "posix")
    assertEquals(ProviderSelector.implementationFor("http", "Linux"), "posix")
    assertEquals(ProviderSelector.implementationFor("fs", "Linux"), "posix")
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
      """### Builtin: printLine(line: string) -> unit
        |@effects terminal.write
        |Writes line to stdout followed by a newline.
        |
        |### Builtin: terminalEnableRaw() -> unit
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
        |_ = printLine("ready")
        |_ = terminalEnableRaw()
        |_ = readKey(0)
        |_ = terminalRestore()
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "ready\n")

  test("links and runs expanded terminal stdout helpers"):
    val (outputDir, result) = linkImportedProgram(
      """@import std/runtime/terminal.md
        |
        |### Flow: Main() -> unit
        |@effects terminal.write
        |terminalWrite("ready")
        |printLine(" ok")
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "ready ok\n")

  test("links and runs imported terminal stdout output"):
    val (outputDir, result) = linkImportedProgram(
      """@import std/runtime/terminal.md
        |
        |### Flow: Main(line: string) -> unit
        |@effects terminal.write
        |_ = printLine(line)
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString, "server started")).!!
    assertEquals(output, "server started\n")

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

  test("links expanded http request helpers"):
    val (_, result) = linkImportedProgram(
      """@import std/runtime/http.md
        |
        |### Flow: Main(conn: int) -> unit
        |@effects http.read, http.write
        |body = httpBody(conn)
        |contentType = httpHeader(conn, "content-type")
        |httpSendText(conn, 200, body)
        |httpSendJson(conn, 200, contentType)
        |httpSendHtml(conn, 200, "<p>ok</p>")
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))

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

  test("links and runs filesystem stat on a missing path"):
    val (outputDir, result) = linkImportedProgram(
      """@import std/runtime/fs.md
        |
        |### Flow: Main(path: string) -> result: bool
        |@effects fs.stat
        |stat = fsStat(path)
        |result = stat.exists
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val missingPath = Files.createTempDirectory("formosa-missing-path-").resolve("missing.txt")
    assertEquals(runBinary(outputDir, missingPath.toString), "0")

  test("links and runs a text filesystem roundtrip"):
    val (outputDir, result) = linkImportedProgram(
      """@import std/runtime/fs.md
        |
        |### Flow: Main(path: string) -> result: string
        |@effects fs.write, fs.append, fs.read
        |_ = fsWriteText(path, "hello")
        |_ = fsAppendText(path, " world")
        |read = fsReadText(path)
        |result = read.content
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val path = Files.createTempFile("formosa-fs-text-", ".txt")
    Files.deleteIfExists(path)
    assertEquals(runBinary(outputDir, path.toString), "hello world")
    assertEquals(Files.readString(path), "hello world")

  test("links and runs expanded filesystem operations and helper flows"):
    val (outputDir, result) = linkImportedProgram(
      """@import std/runtime/fs.md
        |
        |### Flow: Main(dir: string, first: string, second: string) -> result: bool
        |@effects fs.stat, fs.write
        |created = fsCreateDir(dir)
        |_ = fsWriteText(first, "hello")
        |renamed = fsRename(first, second)
        |isFile = fsIsFile(second)
        |removedFile = fsRemoveFile(second)
        |removedDir = fsRemoveDir(dir)
        |result = created.ok and renamed.ok and isFile and removedFile.ok and removedDir.ok
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val root = Files.createTempDirectory("formosa-fs-expanded-")
    val dir = root.resolve("child")
    val first = dir.resolve("first.txt")
    val second = dir.resolve("second.txt")
    assertEquals(runBinary(outputDir, dir.toString, first.toString, second.toString), "1")

  test("returns a non-zero error code for invalid UTF-8 text reads"):
    val (outputDir, result) = linkImportedProgram(
      """@import std/runtime/fs.md
        |
        |### Flow: Main(path: string) -> result: int
        |@effects fs.read
        |read = fsReadText(path)
        |result = read.code
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val path = Files.createTempFile("formosa-fs-invalid-", ".bin")
    Files.write(path, Array[Byte](0xC3.toByte, 0x28.toByte))
    val code = runBinary(outputDir, path.toString).toInt
    assert(code > 0, clues(code))

  test("reads, writes, and appends raw bytes through the filesystem runtime"):
    val (outputDir, result) = linkImportedProgram(
      """@import std/runtime/fs.md
        |
        |### Flow: Main(src: string, dst: string) -> result: long
        |@effects fs.read, fs.write, fs.append, fs.stat
        |raw = fsReadBytes(src)
        |_ = fsWriteBytes(dst, raw.content)
        |_ = fsAppendBytes(dst, raw.content)
        |stat = fsStat(dst)
        |result = stat.size
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val src = Files.createTempFile("formosa-fs-src-", ".bin")
    val dst = Files.createTempFile("formosa-fs-dst-", ".bin")
    val bytes = Array[Byte](0x00.toByte, 0x7F.toByte, 0xFF.toByte, 0x2A.toByte)
    Files.write(src, bytes)
    Files.deleteIfExists(dst)
    assertEquals(runBinary(outputDir, src.toString, dst.toString), "8")
    assertEquals(Files.readAllBytes(dst).toSeq, (bytes ++ bytes).toSeq)

  test("links and runs expanded random and time helpers"):
    val (outputDir, result) = linkImportedProgram(
      """@import std/runtime/random.md
        |@import std/runtime/time.md
        |
        |### Flow: Main() -> result: int
        |@effects random, time.now
        |n = randomIntBetween(3, 1)
        |t = nowUnixMs()
        |result = n
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = runBinary(outputDir).toInt
    assert(output >= 1 && output <= 3, clues(output))

  test("links and runs process capture with stderr"):
    val (outputDir, result) = linkImportedProgram(
      """@import std/runtime/process.md
        |
        |### Flow: Main() -> result: string
        |@effects process.spawn
        |run = processRunCapture("printf err >&2")
        |result = run.err
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    assertEquals(runBinary(outputDir), "err")
