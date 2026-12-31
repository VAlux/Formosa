package entrypoint

import backend.go.GoBackend
import lang.parser.Parser
import lang.compiler.TestRunner
import testsupport.TestSupport.*
import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.file.{Files, Path}

class ImpactCliSuite extends munit.FunSuite:
  import ReportFixtures.*

  private def invoke(root: Path, expected: Int, args: String*): String =
    val out = ByteArrayOutputStream()
    val err = ByteArrayOutputStream()
    val exit = Console.withOut(PrintStream(out)) {
      Console.withErr(PrintStream(err)) {
        Main.run(args.toArray, () => fail("unexpected provider settings"), root.resolve(".formosa"))
      }
    }
    val result = out.toString("UTF-8")
    assertEquals(exit.value, expected, err.toString("UTF-8") + result)
    if args.contains("--json") then assertEquals(err.size(), 0)
    result

  private def impact(root: Path, file: Path, code: Int = 0, flags: List[String] = Nil): ujson.Value =
    val start = System.nanoTime()
    val result = ujson.read(invoke(root, code, (List("impact", file.toString, "--json") ++ flags)*))
    if sys.env.contains("FORMOSA_MEASURE_IMPACT") then
      val millis = (System.nanoTime() - start) / 1000000L
      val edits = result("changes").arr.map(_("name").str).mkString(",")
      println(s"impact ${file.getFileName} $flags $edits ${millis}ms ${result("summary").render()}")
    assertEquals(result("success").bool, code == 0)
    result

  private def names(r: ujson.Value, field: String) = r(field).arr.map(_("name").str).toSet

  private def flights(root: Path): Path =
    val dir = Path.of("examples/flight-control-system")
    for file <- List("domain.fz", "main.fz", "api.fz", "config.fz", "ui.fz") do
      Files.copy(dir.resolve(file), root.resolve(file))
    val entry = root.resolve("main.fz")
    invoke(root, 0, "snapshot", entry.toString)
    entry

  private def edit(file: Path, from: String, to: String): Unit =
    val src = Files.readString(file)
    assert(src.contains(from), from)
    Files.writeString(file, src.replace(from, to))

  private def solver(): Unit =
    assume(
      sys.env.contains("FORMOSA_Z3_PATH") || sys.env
        .getOrElse("PATH", "")
        .split(java.io.File.pathSeparator)
        .exists(d => Files.isExecutable(Path.of(d, "z3"))),
      "Z3 required"
    )

  test("a generic flow is one entry that affects every caller"):
    withCache { root =>
      val file = Files.writeString(
        root.resolve("main.fz"),
        """struct Pair<A, B>
          |  first: A
          |  second: B
          |
          |flow isBig(n: int) -> out: bool
          |  out = n > 10
          |
          |flow count<T>(items: list<T>, wanted: (T) -> bool) -> total: int
          |  total = items.filter(x => wanted(x)).length
          |
          |flow swap<A, B>(p: Pair<A, B>) -> out: Pair<B, A>
          |  out = {first: p.second, second: p.first}
          |
          |  test swaps
          |    expect swap({first: 1, second: "a"}).first == "a"
          |
          |flow big(xs: list<int>) -> n: int
          |  n = count(xs, isBig)
          |
          |flow words(xs: list<string>) -> n: int
          |  n = count(xs, x => x == "a")
          |
          |flow unused<T>(x: T) -> out: T
          |  out = x
          |
          |flow Main(n: int) -> out: int
          |  out = big([n]) + words([]) + swap({first: "a", second: n}).first
          |""".stripMargin
      )
      val target = root.resolve("baseline.json")
      invoke(root, 0, "snapshot", file.toString, "--output", target.toString)
      val entries = ujson.read(Files.readString(target))("declarations").arr
      val ids = entries.map(_("id").str).toList
      assertEquals(ids.filter(_.exists("<#(".contains(_))), Nil)
      assertEquals(ids.count(_ == "call:count"), 1)
      def reachable(name: String) = entries.find(_("id").str == s"call:$name").get("reachable").bool
      assert(reachable("count") && reachable("swap") && !reachable("unused"))
      val flags = List("--baseline", target.toString)
      def affected(from: String, to: String): Set[String] =
        edit(file, from, to)
        val report = impact(root, file, flags = flags)
        edit(file, to, from)
        names(report, "changes") ++ names(report, "review")
      assert(Set("big", "words", "Main").subsetOf(affected("wanted(x)).length", "wanted(x)).length + 1")))
      assertEquals(affected("n > 10", "n > 11") -- Set("isBig"), Set("big", "Main"))
      assert(Set("swap", "Main").subsetOf(affected("  first: A\n  second: B", "  second: B\n  first: A")))
    }

  test("local and explicit snapshots are stable and failed writes preserve the baseline"):
    withCache { root =>
      val file = Files.writeString(
        root.resolve("main.fz"),
        """flow Main(x: bool) -> answer: bool
        |  @ensures answer == x
        |  answer = x
        |  test check
        |    expect Main(true)""".stripMargin
      )
      val target = root.resolve("baseline.json")
      assert(!impact(root, file, 1)("complete").bool)
      assert(!Files.exists(root.resolve(".formosa")))
      invoke(root, 0, "snapshot", file.toString, "--output", target.toString)
      val saved = Files.readString(target)
      assert(!saved.contains("answer == x"))
      val flags = List("--baseline", target.toString)
      edit(file, "  @ensures answer == x", "  // comment\n  @ensures (result == x)")
      val first = impact(root, file, flags = flags)
      assertEquals(first("changes").arr.size, 0)
      assertEquals(impact(root, file, flags = flags).render(), first.render())
      edit(file, "Main(true)", "Main(false)")
      val change = impact(root, file, flags = flags)
      assertEquals(names(change, "tests"), Set("Main / check"))
      assert(!change("relink").bool && change("proofs").arr.isEmpty)
      Files.writeString(file, "bad program")
      invoke(root, 1, "snapshot", file.toString, "--output", target.toString)
      assertEquals(Files.readString(target), saved)
      Files.writeString(target, saved.replace("\"schemaVersion\": 2", "\"schemaVersion\": 99"))
      assert(impact(root, file, 1, flags)("diagnostics")(0)("message").str.contains("Incompatible"))
      Files.writeString(target, "{")
      assert(!impact(root, file, 1, flags)("complete").bool)
    }

  test("a constant edit reports the constant and the flows, contracts and tests that use it"):
    withCache { root =>
      val file = Files.writeString(
        root.resolve("main.fz"),
        """const Limit = 9
          |flow capped(n: int) -> r: int
          |  @ensures result <= Limit
          |  r = if n > Limit then Limit else n
          |  test top
          |    expect capped(50) == Limit
          |flow same(n: int) -> r: int
          |  r = n
          |flow Main(n: int) -> r: int
          |  r = capped(same(n))""".stripMargin
      )
      invoke(root, 0, "snapshot", file.toString)
      edit(file, "Limit = 9", "Limit = 8")
      val r = impact(root, file)
      assertEquals(names(r, "changes"), Set("Limit", "capped", "capped / top"))
      assertEquals(names(r, "review"), Set("Main"))
      assertEquals(names(r, "proofs"), Set("capped"))
      assert(r("relink").bool)
    }

  test("a missing Boarding case retains baseline callers and individual tests without proof or reuse claims"):
    withCache { root =>
      val main = flights(root)
      val domain = root.resolve("domain.fz")
      edit(domain, "  Delayed\n", "  Delayed\n  Boarding\n")
      val r = impact(root, main, 1, List("--recheck"))
      assert(!r("complete").bool && r("verification").isNull)
      assert(r("diagnostics").render().contains("Missing cases: Boarding"))
      assertEquals(names(r, "changes"), Set("FlightStatus"))
      assert(
        Set("canTransition", "DecodedStatus", "decodeStatus", "transitionDecisionJson", "Main")
          .subsetOf(names(r, "review"))
      )
      assert(names(r, "tests").contains("transitionDecisionJson / invalid status strings"))
      assertEquals(names(r, "proofs"), Set("canTransition"))
      val text = invoke(root, 1, "impact", main.toString)
      assert(text.contains("36 to 49 combinations"), text)
      assert(text.contains("FlightStatus -> canTransition") && text.contains("domain.fz:"), text)
    }

  test("a label edit reaches the response through static composition without policy invalidation"):
    withCache { root =>
      val main = flights(root)
      edit(root.resolve("ui.fz"), "Operations Desk", "Dispatch Desk")
      val r = impact(root, main)
      assertEquals(names(r, "changes"), Set("appHeader"))
      assertEquals(names(r, "review"), Set("renderIndexBody", "appPage", "responseBody", "responseForRequest", "Main"))
      assert(r("relink").bool && r("verification").isNull)
      assert(r("tests").arr.isEmpty && r("proofs").arr.isEmpty)
      assertEquals(impact(root, main).render(), r.render())
    }

  test("library recheck verifies all policies and shows a named regression without executable predictions"):
    solver()
    withCache { root =>
      flights(root)
      val file = root.resolve("domain.fz")
      invoke(root, 0, "snapshot", file.toString)
      edit(file, "case Cancelled: false", "case Cancelled: toStatus in {Departed}")
      val r = impact(root, file, 1, List("--recheck"))
      assert(r("library").bool && r("relink").isNull)
      val policy = r("verification")("callables").arr.find(_("name").str == "canTransition").get
      assertEquals(policy("status").str, "failed")
      val witness = policy("properties").arr.find(_("outcome").str == "failed").get("counterexample")
      assertEquals(witness("fromStatus").str, "FlightStatus.Cancelled")
      assertEquals(witness("toStatus").str, "FlightStatus.Departed")
    }

  test("Boarding preserves four guarantees, checks 49 decisions and exercises the API"):
    solver()
    withCache { root =>
      val main = flights(root)
      val domain = root.resolve("domain.fz")
      val config = root.resolve("config.fz")
      val api = root.resolve("api.fz")
      val ui = root.resolve("ui.fz")
      edit(domain, "  Delayed\n", "  Delayed\n  Boarding\n")
      edit(domain, "{Delayed, Departed, Cancelled}", "{Delayed, Boarding, Departed, Cancelled}")
      edit(
        domain,
        "case Delayed: toStatus in {Departed, Cancelled}",
        "case Delayed: toStatus in {Boarding, Departed, Cancelled}\n      case Boarding: toStatus in {Departed, Cancelled}"
      )
      edit(config, "  delayed: string", "  delayed: string\n  boarding: string")
      edit(config, "delayed: \"DELAYED\",", "delayed: \"DELAYED\",\n    boarding: \"BOARDING\",")
      edit(api, "BOARDING", "UNKNOWN")
      edit(
        api,
        "    else if text == statuses.departed",
        "    else if text == statuses.boarding then {ok: true, value: FlightStatus.Boarding}\n" +
          "    else if text == statuses.departed"
      )
      edit(
        api,
        "    expect decodeStatus(statuses, \"\").ok",
        """    expect decodeStatus(statuses, "BOARDING") == {ok: true, value: FlightStatus.Boarding}
          |    expect decodeStatus(statuses, "").ok""".stripMargin
      )
      edit(
        api,
        "    expect transitionDecisionFromJson(valid).value.allowed",
        """    expect transitionDecisionFromJson(valid).value.allowed
          |    next = transitionDecisionJson(config, "{\"fromStatus\":\"BOARDING\",\"toStatus\":\"DEPARTED\"}")
          |    expect transitionDecisionFromJson(next).value.allowed""".stripMargin
      )
      edit(ui, "<option>DEPARTED</option>", "<option>BOARDING</option>\n        <option>DEPARTED</option>")
      edit(ui, "\"DELAYED\", \"DEPARTED\"", "\"DELAYED\", \"BOARDING\", \"DEPARTED\"")
      val preview = impact(root, main)
      assertEquals(names(preview, "proofs"), Set("canTransition"))
      val checked = impact(root, main, flags = List("--recheck"))
      val policy = checked("verification")("callables").arr.find(_("name").str == "canTransition").get
      assertEquals(policy("status").str, "proven")
      assertEquals(policy("properties").arr.count(_("outcome").str == "proven"), 4)
      val states = List("Scheduled", "Delayed", "Boarding", "Departed", "InAir", "Landed", "Cancelled")
      val expected = List("0111001", "0011001", "0001001", "0000100", "0000010", "0000000", "0000000")
      val matrix = for
        (source, row) <- states.zip(expected)
        (target, bit) <- states.zip(row)
      yield s"    expect canTransition(FlightStatus.$source, FlightStatus.$target) == ${bit == '1'}"
      edit(
        domain,
        "struct FlightQuery",
        "  test all pairs\n" + matrix.mkString("\n") + "\n\nstruct FlightQuery"
      )
      val core =
        Core(GoBackend, formosaBaseDir = root.resolve(".formosa"))
      unwrap(TestRunner.run(core)(unwrap(Parser.parseProgramDef(api))))
    }

  test("test-only dependencies never enter the build and renamed declarations preserve old paths"):
    withCache { root =>
      val file = Files.writeString(
        root.resolve("main.fz"),
        """flow helper(x: bool) -> y: bool
        |  y = x
        |flow Main(x: bool) -> answer: bool
        |  @ensures answer == x
        |  answer = x
        |  test helper works
        |    expect helper(true)""".stripMargin
      )
      invoke(root, 0, "snapshot", file.toString)
      edit(file, "y = x", "y = not x")
      val r = impact(root, file)
      assertEquals(names(r, "tests"), Set("Main / helper works"))
      assert(r("proofs").arr.isEmpty && !r("relink").bool)
      edit(file, "helper(", "renamed(")
      val changes = impact(root, file)("changes").arr.map(c => c("name").str -> c("action").str).toMap
      assertEquals(changes("helper"), "removed")
      assertEquals(changes("renamed"), "added")
    }

  test("a changed imported flow propagates across diamonds, named tests and recursive calls"):
    withCache { root =>
      val common = Files.writeString(root.resolve("common.fz"), "flow helper(x: bool) -> out: bool\n  out = x")
      for name <- List("left", "right") do
        Files.writeString(
          root.resolve(name + ".fz"),
          s"@import common.fz\nflow $name(x: bool) -> out: bool\n  out = helper(x)"
        )
      val file = Files.writeString(
        root.resolve("main.fz"),
        """@import left.fz
          |@import right.fz
          |flow again(x: bool, n: int) -> out: bool
          |  @requires x or n > 0
          |  @requires n >= 0
          |  @ensures result
          |  @decreases n
          |  out = if x then left(x) else again(true, 0)
          |flow Main(x: bool) -> out: bool
          |  @ensures result
          |  out = if x then again(x, 1) else right(x)
          |  test example
          |    expect Main(true)""".stripMargin
      )
      invoke(root, 0, "snapshot", file.toString)
      edit(common, "out = x", "out = true")
      val r = impact(root, file)
      assertEquals(names(r, "review"), Set("left", "right", "again", "Main"))
      assertEquals(r("review").arr.size, 4)
      assertEquals(names(r, "tests"), Set("Main / example"))
      assertEquals(names(r, "proofs"), Set("again", "Main"))
    }

  test("portable snapshots track external asset contents independently of checkout or declaration location"):
    withCache { root =>
      val file = Files.writeString(
        root.resolve("main.fz"),
        """@asset page.html as page
        |@import shared.fz
        |flow Main() -> text: string
        |  text = html()""".stripMargin
      )
      Files.writeString(
        root.resolve("shared.fz"),
        "@asset page2.html as otherPage\nflow html() -> text: string\n  text = otherPage()"
      )
      Files.writeString(root.resolve("page.html"), "unused")
      Files.writeString(root.resolve("page2.html"), "content that must not be serialized")
      val verifier = new _root_.verification.smt.Z3Verifier()
      def snapshot(dir: Path) =
        val data = unwrap(lang.impact.ProgramDependencies.read(dir.resolve("main.fz"), dir, GoBackend, verifier))
        unwrap(data.program)
        data.snapshot
      val original = snapshot(root)
      val path = root.resolve("portable.json")
      unwrap(lang.impact.ProgramSnapshot.save(original, path))
      assertEquals(unwrap(lang.impact.ProgramSnapshot.load(path, "main.fz", "go")), original)
      assert(!Files.readString(path).contains("content that must not be serialized"))
      val copy = Files.createDirectory(root.resolve("copy"))
      for name <- List("main.fz", "shared.fz", "page.html", "page2.html") do
        Files.copy(root.resolve(name), copy.resolve(name))
      assertEquals(snapshot(copy), original)
      invoke(root, 0, "snapshot", file.toString)
      edit(root.resolve("main.fz"), "shared.fz", "moved.fz")
      Files.move(root.resolve("shared.fz"), root.resolve("moved.fz"))
      assert(impact(root, file)("changes").arr.isEmpty)
      Files.writeString(root.resolve("page2.html"), "new content")
      val result = impact(root, file)
      assertEquals(names(result, "changes"), Set("otherPage"))
      assertEquals(names(result, "review"), Set("html", "Main"))
      assert(result("relink").bool)
    }
