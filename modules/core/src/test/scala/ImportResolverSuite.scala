import lang.model.FormosaType
import lang.{DiagnosticDomain, ImportResolver, Port}
import testsupport.TestSupport.*

import java.nio.file.{Files, Path}
import scala.util.Using

class ImportResolverSuite extends munit.FunSuite:

  /** Writes `content` to `dir/name` and returns the path. */
  private def write(dir: Path, name: String, content: String): Path =
    val p = dir.resolve(name)
    Files.createDirectories(p.getParent)
    Files.writeString(p, content)
    p

  private val tmp = FunFixture[Path](
    setup    = _ => Files.createTempDirectory("formosa-import-test-"),
    teardown = dir => deleteRecursively(dir)
  )

  private def deleteRecursively(path: Path): Unit =
    if Files.isDirectory(path) then
      Files.list(path).forEach(deleteRecursively)
    Files.deleteIfExists(path)

  private def load(path: Path) =
    unwrap(ImportResolver.load(path))

  // ---------------------------------------------------------------------------

  tmp.test("single file without imports loads identically to parseProgramDef") { dir =>
    val f = write(dir, "prog.fz",
      """|flow add(a: int, b: int) -> int
         |  add = a + b
         |""".stripMargin)
    val pd = load(f)
    assertEquals(pd.flows.length, 1)
    assertEquals(pd.flows.head.name, "add")
  }

  tmp.test("imported flow is visible to the importer's flow") { dir =>
    write(dir, "lib.fz",
      """|flow double(x: int) -> int
         |  double = x * 2
         |""".stripMargin)
    val main = write(dir, "main.fz",
      """|@import lib.fz
         |flow Main(n: int) -> r: int
         |  r = double(n)
         |""".stripMargin)
    val pd = load(main)
    assertEquals(pd.flows.map(_.name), List("double", "Main"))
  }

  tmp.test("imported struct is usable as a port type in importer's flow") { dir =>
    write(dir, "types.fz",
      """|struct Vec2
         |  x: double
         |  y: double
         |""".stripMargin)
    val main = write(dir, "main.fz",
      """|@import types.fz
         |flow norm(v: Vec2) -> double
         |  norm = v.x
         |""".stripMargin)
    val pd = load(main)
    assertEquals(pd.structs.map(_.name), List("Vec2"))
    assertEquals(pd.flows.head.inputs.head.tpe, FormosaType.Named("Vec2"))
  }

  tmp.test("transitive import: A imports B imports C; C's flow visible in A's flow") { dir =>
    write(dir, "c.fz",
      """|flow triple(x: int) -> int
         |  triple = x * 3
         |""".stripMargin)
    write(dir, "b.fz",
      """|@import c.fz
         |flow double(x: int) -> int
         |  double = x * 2
         |""".stripMargin)
    val main = write(dir, "a.fz",
      """|@import b.fz
         |flow Main(n: int) -> t: int
         |  t = triple(n)
         |""".stripMargin)
    val pd = load(main)
    val flowNames = pd.flows.map(_.name).toSet
    assert(flowNames.contains("triple"), s"Expected 'triple' in $flowNames")
    assert(flowNames.contains("double"), s"Expected 'double' in $flowNames")
  }

  tmp.test("diamond import: shared dependency is included exactly once") { dir =>
    write(dir, "d.fz",
      """|flow base(x: int) -> int
         |  base = x
         |""".stripMargin)
    write(dir, "b.fz",
      """|@import d.fz
         |flow bfn(x: int) -> int
         |  bfn = x
         |""".stripMargin)
    write(dir, "c.fz",
      """|@import d.fz
         |flow cfn(x: int) -> int
         |  cfn = x
         |""".stripMargin)
    val main = write(dir, "a.fz",
      """|@import b.fz
         |@import c.fz
         |flow Main(n: int) -> r: int
         |  r = base(n)
         |""".stripMargin)
    val pd = load(main)
    val baseCount = pd.flows.count(_.name == "base")
    assertEquals(baseCount, 1)
  }

  tmp.test("Main flow in imported file is excluded from the result") { dir =>
    write(dir, "lib.fz",
      """|flow add(a: int, b: int) -> int
         |  add = a + b
         |
         |flow Main(a: int, b: int) -> int
         |  r = add(a, b)
         |""".stripMargin)
    val main = write(dir, "main.fz",
      """|@import lib.fz
         |flow Main(x: int, y: int) -> r: int
         |  r = add(x, y)
         |""".stripMargin)
    val pd = load(main)
    // Only one Main flow — the local one
    assertEquals(pd.flows.count(_.name.equalsIgnoreCase("Main")), 1)
  }

  tmp.test("circular import raises an error") { dir =>
    write(dir, "b.fz", "@import a.fz\nflow f(x: int) -> f: int\n  f = x\n")
    val a = write(dir, "a.fz", "@import b.fz\nflow g(x: int) -> g: int\n  g = x\n")
    assert(expectFailure(ImportResolver.load(a)).diagnostics.nonEmpty)
  }

  tmp.test("name conflict between two imported files raises an error") { dir =>
    write(dir, "lib1.fz",
      """|flow add(a: int, b: int) -> int
         |  add = a + b
         |""".stripMargin)
    write(dir, "lib2.fz",
      """|flow add(a: int, b: int) -> int
         |  add = a + b
         |""".stripMargin)
    val main = write(dir, "main.fz",
      """|@import lib1.fz
         |@import lib2.fz
         |""".stripMargin)
    assert(expectFailure(ImportResolver.load(main)).diagnostics.nonEmpty)
  }

  tmp.test("name conflict between local definition and import raises an error") { dir =>
    write(dir, "lib.fz",
      """|flow add(a: int, b: int) -> int
         |  add = a + b
         |""".stripMargin)
    val main = write(dir, "main.fz",
      """|@import lib.fz
         |flow add(a: int, b: int) -> add: int
         |  add = a + b
         |""".stripMargin)
    assert(expectFailure(ImportResolver.load(main)).diagnostics.nonEmpty)
  }

  tmp.test("import path is resolved relative to the importing file's directory") { dir =>
    val sub = dir.resolve("sub")
    Files.createDirectories(sub)
    write(sub, "lib.fz",
      """|flow inc(x: int) -> int
         |  inc = x + 1
         |""".stripMargin)
    val main = write(dir, "main.fz",
      """|@import sub/lib.fz
         |flow Main(n: int) -> r: int
         |  r = inc(n)
         |""".stripMargin)
    val pd = load(main)
    assertEquals(pd.flows.map(_.name), List("inc", "Main"))
  }

  tmp.test("importing a non-existent file raises an error") { dir =>
    val main = write(dir, "main.fz", "@import missing.fz\n")
    val report = expectFailure(ImportResolver.load(main))
    assertEquals(report.diagnostics.head.domain, DiagnosticDomain.importing)
    assertEquals(report.diagnostics.head.source.map(_.line), Some(1))
  }

  tmp.test("bundled stdlib import is visible to a filesystem program") { dir =>
    val main = write(dir, "main.fz",
      """|@import std/foundation.fz
         |flow Main(n: int) -> r: bool
         |  r = between(n, 0, 10)
         |""".stripMargin)
    val pd = load(main)
    assert(pd.flows.exists(_.name == "between"))
    assert(pd.flows.exists(_.name == "clampLong"))
    assert(pd.flows.exists(_.name == "concatString"))
    assertEquals(pd.flows.last.name, "Main")
  }

  tmp.test("bundled stdlib runtime import contributes builtins") { dir =>
    val main = write(dir, "main.fz",
      """|@import std/runtime/time.fz
         |@import std/runtime/random.fz
         |@import std/runtime/terminal.fz
         |flow Main() -> result: int
         |  @effects random, time.sleep, terminal.write
         |  _ = sleepMs(1)
         |  _ = printLine("seed")
         |  result = randomInt()
         |""".stripMargin)
    val pd = load(main)
    assert(pd.builtins.exists(_.name == "sleepMs"))
    assert(pd.builtins.exists(_.name == "randomInt"))
    assert(pd.builtins.exists(_.name == "printLine"))
    assertEquals(pd.flows.last.name, "Main")
  }

  tmp.test("bundled aggregate runtime import contributes runtime builtins and helper flows") { dir =>
    val main = write(dir, "main.fz",
      """|@import std/runtime.fz
         |flow Main(path: string) -> result: bool
         |  @effects fs.stat
         |  result = fsExists(path)
         |""".stripMargin)
    val pd = load(main)
    assert(pd.builtins.exists(_.name == "httpHeader"))
    assert(pd.builtins.exists(_.name == "randomIntBetween"))
    assert(pd.builtins.exists(_.name == "terminalWrite"))
    assert(pd.flows.exists(_.name == "fsExists"))
    assertEquals(pd.flows.last.name, "Main")
  }

  tmp.test("bundled filesystem runtime import contributes structs and builtins") { dir =>
    val main = write(dir, "main.fz",
      """|@import std/runtime/fs.fz
         |flow Main(path: string) -> result: bool
         |  @effects fs.stat
         |  stat = fsStat(path)
         |  result = stat.exists
         |""".stripMargin)
    val pd = load(main)
    assert(pd.structs.exists(_.name == "FsReadBytesResult"))
    assert(pd.builtins.exists(_.name == "fsReadBytes"))
    assert(pd.builtins.exists(_.name == "fsAppendText"))
    assert(pd.flows.exists(_.name == "fsExists"))
    assertEquals(pd.flows.last.name, "Main")
  }
