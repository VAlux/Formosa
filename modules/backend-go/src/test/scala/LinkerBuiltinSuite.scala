import lang.compiler.{Linker, LinkerContext}
import lang.parser.Parser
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
        assets = Map.empty,
        builtinDefs = program.builtins.map(b => b.name -> b).toMap,
        allFlows = Map.empty,
        structs = program.structs,
        enums = program.enums,
        outputDir = outputDir,
        artifactName = "main"
      )
    ))
    (outputDir, result)

  private def linkImportedProgram(src: String) =
    val dir = Files.createTempDirectory("formosa-linker-imported-")
    val main = dir.resolve("main.fz")
    Files.writeString(main, src)
    val program = unwrap(Parser.parseProgramDef(main))
    val outputDir = Files.createTempDirectory("formosa-linker-builtin-")
    val result = unwrap(Linker().link(
      LinkerContext(
        flow = program.orderedFlows.find(_.name == "Main").get,
        assets = program.staticAssets.map(asset => asset.name -> asset).toMap,
        builtinDefs = program.builtins.map(b => b.name -> b).toMap,
        allFlows = program.orderedFlows.filterNot(_.name == "Main").map(flow => flow.name -> flow).toMap,
        structs = program.structs,
        enums = program.enums,
        outputDir = outputDir,
        artifactName = "main"
      )
    ))
    (outputDir, result)

  private def runBinary(outputDir: Path, args: String*): String =
    Process(outputDir.resolve("main").toString +: args.toList).!!.trim

  test("cleans stale top-level Go files before linking"):
    val program = unwrap(Parser.parseProgramDef(
      """flow Main() -> result: int
        |  result = 1
        |""".stripMargin
    ))
    val outputDir = Files.createTempDirectory("formosa-linker-stale-")
    val staleHarness = outputDir.resolve("old_harness.go")
    Files.writeString(staleHarness, "package main\n\nfunc main() {}\n")

    val result = unwrap(Linker().link(
      LinkerContext(
        flow = program.orderedFlows.find(_.name == "Main").get,
        assets = Map.empty,
        builtinDefs = Map.empty,
        allFlows = Map.empty,
        structs = program.structs,
        outputDir = outputDir,
        artifactName = "main"
      )
    ))

    assert(result.success, clues(result.stderr, result.stdout))
    assert(!Files.exists(staleHarness))
    assertEquals(runBinary(outputDir), "1")

  test("writes binaries to the requested relative output directory"):
    Files.createDirectories(Path.of("target"))
    val outputDir = Files.createTempDirectory(Path.of("target"), "formosa-linker-relative-")
    assert(!outputDir.isAbsolute, s"test setup expected a relative output directory, got $outputDir")
    val program = unwrap(Parser.parseProgramDef(
      """flow Main() -> result: int
        |  result = 7
        |""".stripMargin
    ))

    val result = unwrap(Linker().link(
      LinkerContext(
        flow = program.orderedFlows.find(_.name == "Main").get,
        assets = Map.empty,
        builtinDefs = Map.empty,
        allFlows = Map.empty,
        structs = program.structs,
        outputDir = outputDir,
        artifactName = "main"
      )
    ))

    assert(result.success, clues(result.stderr, result.stdout))
    assert(Files.isExecutable(outputDir.resolve("main")), s"expected binary at ${outputDir.resolve("main")}")
    assert(!Files.exists(outputDir.resolve(outputDir).resolve("main")))
    assertEquals(runBinary(outputDir), "7")

  private def linkFileProgram(main: Path) =
    val program = unwrap(Parser.parseProgramDef(main))
    val outputDir = Files.createTempDirectory("formosa-linker-web-")
    val result = unwrap(Linker().link(
      LinkerContext(
        flow = program.orderedFlows.find(_.name == "Main").get,
        assets = Map.empty,
        builtinDefs = program.builtins.map(b => b.name -> b).toMap,
        generatedDefs = program.generatedCallables.map(g => g.name -> g).toMap,
        allFlows = program.orderedFlows.filterNot(_.name == "Main").map(flow => flow.name -> flow).toMap,
        structs = program.structs,
        outputDir = outputDir,
        artifactName = "main"
      )
    ))
    assert(result.success, clues(result.stderr, result.stdout))
    outputDir

  test("links a program that uses a runtime-backed builtin"):
    val (_, result) = linkProgram(
      """builtin randomInt() -> result: int
        |  @effects random
        |  Returns a pseudo-random integer.
        |
        |flow Main() -> result: int
        |  result = randomInt()
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    assert(result.success)

  test("links generated asset callables"):
    val dir = Files.createTempDirectory("formosa-web-asset-")
    Files.createDirectories(dir.resolve("web"))
    Files.writeString(dir.resolve("web/app.css"), "body { color: red; }\n")
    val main = dir.resolve("main.fz")
    Files.writeString(
      main,
      """@asset web/app.css as appCss
        |
        |flow Main() -> body: string
        |  body = appCss()
        |""".stripMargin
    )

    val outputDir = linkFileProgram(main)
    assertEquals(runBinary(outputDir), "body { color: red; }")

  test("links parameterized assets with HTML escaping and JSON insertion"):
    val dir = Files.createTempDirectory("formosa-web-template-")
    Files.createDirectories(dir.resolve("web"))
    Files.writeString(dir.resolve("web/index.html"), "<h1>{{ model.title }}</h1><script>seed={{ json model }}</script>")
    val main = dir.resolve("main.fz")
    Files.writeString(
      main,
      """@asset web/index.html as renderIndex(model: PageModel)
        |
        |struct PageModel
        |  title: string
        |  count: int
        |
        |flow Main() -> body: html
        |  model = {"title": "A & B", "count": 7}
        |  body = renderIndex(model)
        |""".stripMargin
    )

    val outputDir = linkFileProgram(main)
    val output = runBinary(outputDir)
    assert(output.contains("<h1>A &amp; B</h1>"), output)
    assert(output.contains("""seed={"title":"A \u0026 B","count":7}"""), output)

  test("links derived JSON encoder for structs"):
    val dir = Files.createTempDirectory("formosa-web-to-json-")
    val main = dir.resolve("main.fz")
    Files.writeString(
      main,
      """struct PageModel
        |  @derives json as pageModelToJson
        |  title: string
        |  count: int
        |
        |flow Main() -> body: string
        |  model = {"title": "Quote \" here", "count": 7}
        |  body = pageModelToJson(model)
        |""".stripMargin
    )

    val program = unwrap(Parser.parseProgramDef(main))
    assert(!program.structs.exists(_.name == "PageModelJsonResult"))
    val outputDir = linkFileProgram(main)
    assertEquals(runBinary(outputDir), """{"title":"Quote \" here","count":7}""")

  test("links derived JSON decoder with validation"):
    val dir = Files.createTempDirectory("formosa-json-decode-")
    val main = dir.resolve("main.fz")
    Files.writeString(
      main,
      """struct Counts
        |  items: [int: 2]
        |
        |struct PageModel
        |  @derives json as pageModelToJson, pageModelFromJson
        |  title: string
        |  count: int
        |  flags: [bool: 2]
        |  nested: Counts
        |
        |flow Main() -> body: string
        |  decoded = pageModelFromJson("{\"title\":\"A\",\"count\":7,\"flags\":[true,false],\"nested\":{\"items\":[3,4]},\"extra\":1}")
        |  body = if decoded.ok then pageModelToJson(decoded.value) else decoded.error
        |""".stripMargin
    )

    val outputDir = linkFileProgram(main)
    assertEquals(runBinary(outputDir), """{"title":"A","count":7,"flags":[true,false],"nested":{"items":[3,4]}}""")

  test("derived JSON decoder reports shape errors"):
    val dir = Files.createTempDirectory("formosa-json-decode-error-")
    val main = dir.resolve("main.fz")
    Files.writeString(
      main,
      """struct PageModel
        |  @derives json as pageModelToJson, pageModelFromJson
        |  title: string
        |  count: int
        |
        |flow Main() -> body: string
        |  decoded = pageModelFromJson("{\"title\":\"A\"}")
        |  body = if decoded.ok then pageModelToJson(decoded.value) else decoded.error
        |""".stripMargin
    )

    val outputDir = linkFileProgram(main)
    assert(runBinary(outputDir).contains("missing field 'count'"))

  test("toJson is unresolved without a user-defined callable"):
    val report = expectFailure(
      Parser.parseProgramDef(
        """struct PageModel
          |  title: string
          |
          |flow Main() -> body: string
          |  model = {"title": "A"}
          |  body = toJson(model)
          |""".stripMargin
      )
    )

    assert(report.diagnostics.exists(_.message.contains("Unknown static asset, builtin, generated callable, or flow 'toJson'")))

  test("effect-driven unit Main runs without synthetic output"):
    val (outputDir, result) = linkProgram(
      """builtin sleepMs(ms: int) -> unit
        |  @effects time.sleep
        |  Sleeps for the requested number of milliseconds.
        |
        |flow Main() -> unit
        |  _ = sleepMs(1)
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "")

  test("links and runs a structured loop in Main"):
    val (outputDir, result) = linkProgram(
      """flow Main() -> unit
        |  _ =
        |    loop (i = 0):
        |      if true then
        |        yield unit
        |      else
        |        recur(i)
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "")

  test("links and runs mutable-looking while sugar in Main"):
    val (outputDir, result) = linkProgram(
      """flow Main() -> unit
        |  var done = false
        |  while done:
        |    done := false
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "")

  test("links and runs effects in statement branches and unused bindings"):
    val (outputDir, result) = linkImportedProgram(
      """@import std/runtime/terminal.fz
        |
        |flow Main() -> unit
        |  @effects terminal.write
        |  unused = 1 + 2
        |  var i = 0
        |  while i < 3:
        |    if i == 1:
        |      printLine("one")
        |    else:
        |      terminalWrite("-")
        |    i := i + 1
        |  printLine("end")
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "-one\n-end\n")

  test("links and runs expanded terminal stdout helpers"):
    val (outputDir, result) = linkImportedProgram(
      """@import std/runtime/terminal.fz
        |
        |flow Main() -> unit
        |  @effects terminal.write
        |  terminalWrite("ready")
        |  printLine(" ok")
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "ready ok\n")

  test("links and runs imported terminal stdout output"):
    val (outputDir, result) = linkImportedProgram(
      """@import std/runtime/terminal.fz
        |
        |flow Main(line: string) -> unit
        |  @effects terminal.write
        |  _ = printLine(line)
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString, "server started")).!!
    assertEquals(output, "server started\n")

  test("links imported raw terminal helpers"):
    val (_, result) = linkImportedProgram(
      """@import std/runtime/terminal.fz
        |
        |flow Main() -> result: int
        |  @effects terminal.raw, terminal.read
        |  terminalEnableRaw()
        |  result = readKey(0)
        |  terminalRestore()
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))

  test("links and runs a minimal http provider sketch"):
    val (outputDir, result) = linkProgram(
      """builtin httpListen(port: int) -> server: int
        |  @effects http.listen
        |  Starts a blocking TCP listener on the given port and returns a server handle.
        |
        |builtin httpClose(conn: int) -> unit
        |  @effects http.close
        |  Closes a connection or server handle.
        |
        |flow Main() -> unit
        |  server = httpListen(0)
        |  _ = httpClose(server)
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "")

  test("links expanded http request helpers"):
    val (_, result) = linkImportedProgram(
      """@import std/runtime/http.fz
        |
        |flow Main(conn: int) -> unit
        |  @effects http.read, http.write
        |  body = httpBody(conn)
        |  contentType = httpHeader(conn, "content-type")
        |  httpSendText(conn, 200, body)
        |  httpSendJson(conn, 200, contentType)
        |  httpSendHtml(conn, 200, trustedHtml("<p>ok</p>"))
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))

  test("links and runs array literals and indexing in Main"):
    val (outputDir, result) = linkProgram(
      """flow Main() -> result: int
        |  values = [4, 5, 6]
        |  result = values[1]
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = Process(Seq(outputDir.resolve("main").toString)).!!
    assertEquals(output, "5\n")

  test("links and runs filesystem stat on a missing path"):
    val (outputDir, result) = linkImportedProgram(
      """@import std/runtime/fs.fz
        |
        |flow Main(path: string) -> result: bool
        |  @effects fs.stat
        |  stat = fsStat(path)
        |  result = stat.exists
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val missingPath = Files.createTempDirectory("formosa-missing-path-").resolve("missing.txt")
    assertEquals(runBinary(outputDir, missingPath.toString), "0")

  test("links and runs a text filesystem roundtrip"):
    val (outputDir, result) = linkImportedProgram(
      """@import std/runtime/fs.fz
        |
        |flow Main(path: string) -> result: string
        |  @effects fs.write, fs.append, fs.read
        |  _ = fsWriteText(path, "hello")
        |  _ = fsAppendText(path, " world")
        |  read = fsReadText(path)
        |  result = read.content
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val path = Files.createTempFile("formosa-fs-text-", ".txt")
    Files.deleteIfExists(path)
    assertEquals(runBinary(outputDir, path.toString), "hello world")
    assertEquals(Files.readString(path), "hello world")

  test("links and runs expanded filesystem operations and helper flows"):
    val (outputDir, result) = linkImportedProgram(
      """@import std/runtime/fs.fz
        |
        |flow Main(dir: string, first: string, second: string) -> result: bool
        |  @effects fs.stat, fs.write
        |  created = fsCreateDir(dir)
        |  _ = fsWriteText(first, "hello")
        |  renamed = fsRename(first, second)
        |  isFile = fsIsFile(second)
        |  removedFile = fsRemoveFile(second)
        |  removedDir = fsRemoveDir(dir)
        |  result = created.ok and renamed.ok and isFile and removedFile.ok and removedDir.ok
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
      """@import std/runtime/fs.fz
        |
        |flow Main(path: string) -> result: int
        |  @effects fs.read
        |  read = fsReadText(path)
        |  result = read.code
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val path = Files.createTempFile("formosa-fs-invalid-", ".bin")
    Files.write(path, Array[Byte](0xC3.toByte, 0x28.toByte))
    val code = runBinary(outputDir, path.toString).toInt
    assert(code > 0, clues(code))

  test("reads, writes, and appends raw bytes through the filesystem runtime"):
    val (outputDir, result) = linkImportedProgram(
      """@import std/runtime/fs.fz
        |
        |flow Main(src: string, dst: string) -> result: long
        |  @effects fs.read, fs.write, fs.append, fs.stat
        |  raw = fsReadBytes(src)
        |  _ = fsWriteBytes(dst, raw.content)
        |  _ = fsAppendBytes(dst, raw.content)
        |  stat = fsStat(dst)
        |  result = stat.size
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
      """@import std/runtime/random.fz
        |@import std/runtime/time.fz
        |
        |flow Main() -> result: int
        |  @effects random, time.now
        |  n = randomIntBetween(3, 1)
        |  _ = nowUnixMs()
        |  result = n
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    val output = runBinary(outputDir).toInt
    assert(output >= 1 && output <= 3, clues(output))

  test("links and runs process capture with stderr"):
    val (outputDir, result) = linkImportedProgram(
      """@import std/runtime/process.fz
        |
        |flow Main() -> result: string
        |  @effects process.spawn
        |  run = processRunCapture("printf err >&2")
        |  result = run.err
        |""".stripMargin
    )

    assert(result.success, clues(result.stderr, result.stdout))
    assertEquals(runBinary(outputDir), "err")

  test("links enum return values, singleton matches and membership across flows"):
    val (dir, result) = linkImportedProgram(
      """enum Token
        |  Only
        |enum Stage
        |  Pending
        |  Ready
        |  Done
        |flow token() -> t: Token
        |  t = Token.Only
        |flow choose() -> s: Stage
        |  s =
        |    token() match
        |      case Only: Stage.Ready
        |flow Main() -> ok: bool
        |  ok = not choose() in {Pending, Done}
        |""".stripMargin
    )
    assert(result.success, clues(result.stderr, result.stdout))
    assertEquals(runBinary(dir), "1")

  test("links the clock, local time layouts and escaped output"):
    val (dir, result) = linkImportedProgram(
      """@import std/runtime/time.fz
        |@import std/runtime/terminal.fz
        |
        |struct Entry
        |  at: long
        |
        |flow Main() -> unit
        |  start = nowMs()
        |  _ = nowMs()
        |  entry = {at: 0}
        |  printLine(formatLocalTime(entry.at, "timestamp"))
        |  printLine(formatLocalTime(86400000, "date"))
        |  printLine(formatLocalTime(start, "unknown"))
        |  printLine("\\u001b[0m")
        |""".stripMargin.replace("\\\\", "\\")
    )
    assert(result.success, clues(result.stderr, result.stdout))
    val out = Process(Seq(dir.resolve("main").toString), None, "TZ" -> "UTC").!!
    assertEquals(out, "1970-01-01T00:00:00Z\n1970-01-02\n\n\u001b[0m\n")

  test("builds reachable static assets and nested references without a storage directory"):
    val program = unwrap(Parser.parseProgramDef(
      """static asset omitted() -> body: string
        |  @content-type text/html
        |
        |  unused
        |
        |static asset title() -> body: string
        |  @content-type text/html
        |
        |  Formosa
        |
        |static asset page() -> body: string
        |  @content-type text/html
        |  @path web
        |
        |  <h1>{{ title() }}</h1>
        |
        |flow Main() -> body: string
        |  body = page()
        |""".stripMargin
    ))
    val base = Files.createTempDirectory("formosa-static-build-")
    val core = entrypoint.Core(backend.go.GoBackend, base)
    unwrap(lang.compiler.Builder.build(core)(program))
    val output = base.resolve("build/go")
    assertEquals(runBinary(output), "<h1>Formosa\n</h1>")
    assert(Files.isRegularFile(output.resolve("web/page.html")))
    assert(Files.notExists(output.resolve("omitted.html")))
    assert(Files.notExists(base.resolve("cas")))
