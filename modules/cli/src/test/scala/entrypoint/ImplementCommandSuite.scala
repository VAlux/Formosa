package entrypoint

import backend.go.GoBackend
import http.{ChatMessage, CompletionClient, CompletionResult, TokenUsage}
import lang.compiler.Crystalliser
import lang.parser.Parser
import testsupport.TestSupport.unwrap

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.sys.process.*
import scala.util.Using

class ImplementCommandSuite extends munit.FunSuite:
  private class Project:
    val dir: Path = Files.createTempDirectory("formosa-implement-")
    val base: Path = dir.resolve(".formosa")
    def write(name: String, text: String): String = Files.writeString(dir.resolve(name), text).toString
    def run(args: String*): (Int, String, String) =
      val out, err = ByteArrayOutputStream()
      val exit = Console.withOut(PrintStream(out))(Console.withErr(PrintStream(err)) {
        Main.run(args.toArray, () => fail("Provider settings are not needed"), base)
      })
      (exit.value, out.toString("UTF-8"), err.toString("UTF-8"))
    def json(args: String*): (Int, ujson.Value) =
      val (exit, out, _) = run((args :+ "--json")*)
      (exit, ujson.read(out))

  private val spec =
    """block twice(n: int) -> int
      |  Return the input multiplied by two.
      |
      |  test positive
      |    expect twice(21) == 42
      |
      |  test negative
      |    expect twice(-3) == -6
      |
      |flow Main(n: int) -> r: int
      |  r = twice(n)
      |""".stripMargin
  private val good = "func twice(n int32) int32 { return n * 2 }"

  test("the listing shows constants in contracts and tests by value"):
    val p = Project()
    val main = p.write(
      "main.fz",
      """const High = 100
        |block cap(n: int) -> int
        |  @ensures result <= High
        |  Restrict n to at most 100.
        |  test top
        |    expect cap(High + 1) == High
        |flow Main(n: int) -> r: int
        |  r = cap(n)""".stripMargin
    )
    val item = p.json("implement", main)._2("blocks")(0)
    assertEquals(item("ensures")(0).str, "result <= 100")
    assert(!item("tests").render().contains("High"), item.render())
    assert(p.run("implement", main)._2.contains("@ensures result <= 100"))

  test("an agent lists, fixes, builds and shares a block without a provider"):
    val p = Project()
    val main = p.write("main.fz", spec)
    val (listed, work) = p.json("implement", main)
    assertEquals(listed, 0)
    val item = work("blocks")(0)
    assertEquals(item("state").str, "missing")
    assertEquals(item("signature").str, "func twice(n int32) int32")
    assertEquals(item("tests")(0)("source").str, "expect twice(21) == 42")
    assertEquals(p.run("build", main)._1, 1)

    val file = p.write("twice.go", "func twice(n int32) int32 { return n + 21 }")
    val (failed, rejected) = p.json("implement", main, s"twice=$file")
    assertEquals(failed, 1)
    assertEquals(rejected("results")(0)("stage").str, "tests")
    val example = rejected("results")(0)("failedTests")(0)
    assertEquals((example("test").str, example("actual").str, example("expected").str), ("negative", "18", "-6"))

    p.write("twice.go", good)
    val (stored, result) = p.json("implement", main, s"twice=$file")
    assertEquals(stored, 0)
    assertEquals(result("results")(0)("testsPassed").num.toInt, 2)
    assertEquals(p.json("implement", main)._2("blocks").arr.size, 0)
    assertEquals(p.run("build", main)._1, 0)
    assertEquals(Seq(p.base.resolve("build/go/main").toString, "21").!!.trim, "42")

    // Only the files that the documentation says to commit.
    val clone = Project()
    val store = p.base.resolve("backends")
    Using.resource(Files.walk(store))(_.iterator.asScala.toList).filter(Files.isRegularFile(_))
      .filterNot(_.toString.contains("/history/")).foreach { source =>
        val target = clone.base.resolve("backends").resolve(store.relativize(source).toString)
        Files.createDirectories(target.getParent)
        Files.copy(source, target)
      }
    assertEquals(clone.run("build", clone.write("main.fz", spec))._1, 0)

  test("a changed supplied block is stale and can be crystallized again"):
    val p = Project()
    val main = p.write("main.fz", spec)
    assertEquals(p.run("implement", main, s"twice=${p.write("twice.go", good)}")._1, 0)

    var calls = 0
    val client = new CompletionClient:
      def complete(messages: Seq[ChatMessage], temperature: Double) =
        calls += 1
        CompletionResult("func twice(n int32) int32 { return n + n }", TokenUsage.Zero, "fake", "go")
    val core = Core(client, 60, false, GoBackend, None, p.base)
    def crystallize(text: String) = unwrap(Crystalliser.crystallize(core)(unwrap(Parser.parseProgramDef(text))))
    assertEquals(crystallize(spec).cachedCount, 1)
    assertEquals(calls, 0)

    val changed = spec.replace("multiplied by two", "added to itself")
    p.write("main.fz", changed)
    val stale = p.json("implement", main)._2("blocks")(0)
    assertEquals(stale("state").str, "stale")
    assert(stale("previous").str.contains("return n * 2"))
    assertEquals(crystallize(changed).generatedCount, 1)
    assertEquals(calls, 1)
    assertEquals(p.json("implement", main)._2("blocks").arr.size, 0)

    p.write("main.fz", spec)
    assertEquals(p.run("build", main)._1, 0)
    assertEquals(calls, 1)

  test("stores passing blocks even if others fail, and rejects bad requests as a whole"):
    val p = Project()
    val main = p.write("main.fz",
      """@import std/foundation/int.fz
        |
        |block one(n: int) -> int
        |  Return n plus one.
        |
        |block two(n: int) -> int
        |  Return n plus two.
        |
        |static asset note() -> body: string
        |  @content-type text/html
        |  <p>hi</p>
        |
        |flow Main(n: int) -> r: int
        |  r = max(two(one(n)), 0)
        |""".stripMargin)
    val one = p.write("one.go", "func one(n int32) int32 { return n + 1 }")
    val two = p.write("two.go", "func two(n int32) int32 { return missing }")
    val (exit, result) = p.json("implement", main, s"one=$one", s"two=$two")
    assertEquals(exit, 1)
    assertEquals(result("results").arr.map(_("status").str).toList, List("stored", "rejected"))
    assertEquals(result("results")(0)("warnings").arr.size, 1)
    assertEquals(result("results")(1)("stage").str, "build")
    assertEquals(p.json("implement", main)._2("blocks").arr.map(_("name").str).toList, List("two"))
    for (value, message) <- List(
        s"nope=$one" -> "Unknown block", s"max=$one" -> "ships with Formosa", s"note=$one" -> "static asset",
        "one=absent.go" -> "Could not read", "one" -> "Expected NAME=FILE")
    do
      val (code, error) = p.json("implement", main, value)
      assertEquals(code, 1)
      assert(error("diagnostics")(0)("message").str.contains(message), error.render())
    assert(p.json("implement", main, s"one=$one", s"one=$one")._2("diagnostics")(0)("message").str.contains("More than one"))

  test("accepts assets, effects and struct types"):
    val p = Project()
    val main = p.write("main.fz",
      """struct Point
        |  x: int
        |  y: int
        |
        |asset page() -> body: string
        |  @content-type text/html
        |  A greeting page.
        |
        |effect shout(p: Point) -> unit
        |  @effects terminal.write
        |  Print the x coordinate.
        |
        |flow Main(n: int) -> unit
        |  shout({x: n, y: 1})
        |  page()
        |""".stripMargin)
    val blocks = p.json("implement", main)._2("blocks").arr.map(b => b("name").str -> b).toMap
    assertEquals(blocks("page")("contentType").str, "text/html")
    assert(blocks("page")("signature").isNull)
    assert(blocks("shout")("types").str.contains("type Point struct"))
    assertEquals(p.run("implement", main, s"page=${p.write("empty.html", " ")}")._1, 1)
    val page = p.write("page.html", "<h1>Hello</h1>\n")
    val shout = p.write("shout.go", "import \"fmt\"\n\nfunc shout(p Point) { fmt.Println(p.X) }")
    val (exit, out, err) = p.run("implement", main, s"page=$page", s"shout=$shout")
    assertEquals(exit, 0, out + err)
    val built = p.run("build", main)
    assertEquals(built._1, 0, built._3)
    assertEquals(Seq(p.base.resolve("build/go/main").toString, "7").!!.trim, "7")

  private def requireSolver(): Unit =
    assume(
      sys.env.contains("FORMOSA_Z3_PATH") || sys.env.getOrElse("PATH", "").split(java.io.File.pathSeparator)
        .exists(d => Files.isExecutable(Path.of(d, "z3"))),
      "Install Z3 to run verified implementation tests"
    )

  private val contracted =
    """block clamp(x: int) -> int
      |  @ensures result >= 0
      |  Return x with a minimum of zero.
      |  test low
      |    expect clamp(-1) == 0
      |
      |flow floor(x: int) -> y: int
      |  @ensures result >= 0
      |  y = clamp(x)
      |
      |flow Main(x: int) -> y: int
      |  y = floor(x)
      |""".stripMargin

  test("supplied Go stays an assumption, also through an export"):
    requireSolver()
    val p = Project()
    val main = p.write("main.fz", contracted)
    val go = p.write("clamp.go", "func clamp(x int32) int32 { return max(x, 0) }")
    assertEquals(p.run("implement", main, s"clamp=$go")._1, 0)
    val (exit, report) = p.json("report", main, "--require-proven", "floor")
    assertEquals(exit, 1)
    val callables = report("callables").arr.map(c => c("name").str -> c).toMap
    assertEquals((callables("clamp")("origin").str, callables("clamp")("status").str), ("supplied", "assumed"))
    assertEquals(callables("floor")("status").str, "conditional")

    val (saved, restored) = (p.dir.resolve("saved").toString, p.dir.resolve("restored").toString)
    val exported = p.run("export", main, "--backend", "go", "--flow", "floor", "--name", "policy", "--out", saved)
    assertEquals(exported._1, 0, exported._3)
    assertEquals(p.run("export", main, "--from", saved, "--out", restored)._1, 0)
    val again = p.json("report", main, "--export", restored)._2("callables").arr
    assertEquals(again.find(_("name").str == "clamp").get("origin").str, "supplied")

  test("supplied IR is proven or gives a counterexample"):
    requireSolver()
    val p = Project()
    val main = p.write("main.fz", contracted)
    val ir = p.write("clamp.ir", "return x")
    val (exit, wrong) = p.json("implement", main, s"clamp=$ir", "--verified")
    assertEquals(exit, 1)
    assertEquals(wrong("results")(0)("stage").str, "proof")
    assert(wrong("results")(0)("counterexample")("x").str.startsWith("-"))
    p.write("clamp.ir", "return if x < 0 then 0 else x")
    assertEquals(p.json("implement", main, s"clamp=$ir", "--verified")._2("results")(0)("proof").str, "proven")
    assertEquals(p.run("report", main, "--require-proven", "floor", "--require-proven", "clamp")._1, 0)
    assertEquals(p.run("build", main)._1, 0)
