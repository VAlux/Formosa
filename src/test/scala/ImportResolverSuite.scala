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
    val f = write(dir, "prog.md",
      """|### add(a: int, b: int) -> int
         |Returns sum.
         |- add(a=1, b=2) == 3
         |""".stripMargin)
    val pd = load(f)
    assertEquals(pd.blocks.length, 1)
    assertEquals(pd.blocks.head.name, "add")
  }

  tmp.test("imported block is visible to the importer's flow") { dir =>
    write(dir, "lib.md",
      """|### double(x: int) -> int
         |Returns x * 2.
         |- double(x=3) == 6
         |""".stripMargin)
    val main = write(dir, "main.md",
      """|@import lib.md
         |### Flow: Main(n: int) -> r: int
         |r = double(n)
         |""".stripMargin)
    val pd = load(main)
    assertEquals(pd.blocks.map(_.name), List("double"))
    assertEquals(pd.flows.length, 1)
    assertEquals(pd.flows.head.name, "Main")
  }

  tmp.test("imported struct is usable as a port type in importer's block") { dir =>
    write(dir, "types.md",
      """|## Struct: Vec2
         |- x: double
         |- y: double
         |""".stripMargin)
    val main = write(dir, "main.md",
      """|@import types.md
         |### norm(v: Vec2) -> double
         |Returns the length of v.
         |- norm(v={"x": 3.0, "y": 4.0}) == 5.0
         |""".stripMargin)
    val pd = load(main)
    assertEquals(pd.structs.map(_.name), List("Vec2"))
    assertEquals(pd.blocks.head.inputs.head.tpe, FormosaType.Named("Vec2"))
  }

  tmp.test("transitive import: A imports B imports C; C's block visible in A's flow") { dir =>
    write(dir, "c.md",
      """|### triple(x: int) -> int
         |Returns x * 3.
         |- triple(x=2) == 6
         |""".stripMargin)
    write(dir, "b.md",
      """|@import c.md
         |### double(x: int) -> int
         |Returns x * 2.
         |- double(x=3) == 6
         |""".stripMargin)
    val main = write(dir, "a.md",
      """|@import b.md
         |### Flow: Main(n: int) -> t: int
         |t = triple(n)
         |""".stripMargin)
    val pd = load(main)
    val blockNames = pd.blocks.map(_.name).toSet
    assert(blockNames.contains("triple"), s"Expected 'triple' in $blockNames")
    assert(blockNames.contains("double"), s"Expected 'double' in $blockNames")
  }

  tmp.test("diamond import: shared dependency is included exactly once") { dir =>
    write(dir, "d.md",
      """|### base(x: int) -> int
         |Returns x.
         |- base(x=1) == 1
         |""".stripMargin)
    write(dir, "b.md",
      """|@import d.md
         |### bfn(x: int) -> int
         |Returns x + 1.
         |- bfn(x=1) == 2
         |""".stripMargin)
    write(dir, "c.md",
      """|@import d.md
         |### cfn(x: int) -> int
         |Returns x + 2.
         |- cfn(x=1) == 3
         |""".stripMargin)
    val main = write(dir, "a.md",
      """|@import b.md
         |@import c.md
         |### Flow: Main(n: int) -> r: int
         |r = base(n)
         |""".stripMargin)
    val pd = load(main)
    val baseCount = pd.blocks.count(_.name == "base")
    assertEquals(baseCount, 1)
  }

  tmp.test("Main flow in imported file is excluded from the result") { dir =>
    write(dir, "lib.md",
      """|### add(a: int, b: int) -> int
         |Returns sum.
         |- add(a=1, b=2) == 3
         |
         |### Flow: Main(a: int, b: int) -> int
         |r = add(a, b)
         |""".stripMargin)
    val main = write(dir, "main.md",
      """|@import lib.md
         |### Flow: Main(x: int, y: int) -> r: int
         |r = add(x, y)
         |""".stripMargin)
    val pd = load(main)
    // Only one Main flow — the local one
    assertEquals(pd.flows.count(_.name.equalsIgnoreCase("Main")), 1)
  }

  tmp.test("circular import raises an error") { dir =>
    write(dir, "b.md", "@import a.md\n### f(x: int) -> f: int\nDesc.\n- f(x=1) == 1\n")
    val a = write(dir, "a.md", "@import b.md\n### g(x: int) -> g: int\nDesc.\n- g(x=1) == 1\n")
    assert(expectFailure(ImportResolver.load(a)).diagnostics.nonEmpty)
  }

  tmp.test("name conflict between two imported files raises an error") { dir =>
    write(dir, "lib1.md",
      """|### add(a: int, b: int) -> int
         |Returns sum.
         |- add(a=1, b=2) == 3
         |""".stripMargin)
    write(dir, "lib2.md",
      """|### add(a: int, b: int) -> int
         |Also returns sum.
         |- add(a=2, b=3) == 5
         |""".stripMargin)
    val main = write(dir, "main.md",
      """|@import lib1.md
         |@import lib2.md
         |""".stripMargin)
    assert(expectFailure(ImportResolver.load(main)).diagnostics.nonEmpty)
  }

  tmp.test("name conflict between local definition and import raises an error") { dir =>
    write(dir, "lib.md",
      """|### add(a: int, b: int) -> int
         |Returns sum.
         |- add(a=1, b=2) == 3
         |""".stripMargin)
    val main = write(dir, "main.md",
      """|@import lib.md
         |### add(a: int, b: int) -> add: int
         |Also returns sum.
         |- add(a=2, b=3) == 5
         |""".stripMargin)
    assert(expectFailure(ImportResolver.load(main)).diagnostics.nonEmpty)
  }

  tmp.test("import path is resolved relative to the importing file's directory") { dir =>
    val sub = dir.resolve("sub")
    Files.createDirectories(sub)
    write(sub, "lib.md",
      """|### inc(x: int) -> int
         |Returns x + 1.
         |- inc(x=1) == 2
         |""".stripMargin)
    val main = write(dir, "main.md",
      """|@import sub/lib.md
         |### Flow: Main(n: int) -> r: int
         |r = inc(n)
         |""".stripMargin)
    val pd = load(main)
    assertEquals(pd.blocks.map(_.name), List("inc"))
  }

  tmp.test("importing a non-existent file raises an error") { dir =>
    val main = write(dir, "main.md", "@import missing.md\n")
    val report = expectFailure(ImportResolver.load(main))
    assertEquals(report.diagnostics.head.domain, DiagnosticDomain.importing)
    assertEquals(report.diagnostics.head.source.map(_.line), Some(1))
  }

  tmp.test("bundled stdlib import is visible to a filesystem program") { dir =>
    val main = write(dir, "main.md",
      """|@import std/foundation.md
         |### Flow: Main(n: int) -> r: bool
         |r = between(n, 0, 10)
         |""".stripMargin)
    val pd = load(main)
    assert(pd.blocks.exists(_.name == "inc"))
    assert(pd.blocks.exists(_.name == "between"))
    assert(pd.blocks.exists(_.name == "eqString"))
    assertEquals(pd.flows.map(_.name), List("Main"))
  }

  tmp.test("bundled stdlib runtime import contributes builtins") { dir =>
    val main = write(dir, "main.md",
      """|@import std/runtime/time.md
         |@import std/runtime/random.md
         |@import std/runtime/terminal.md
         |### Flow: Main() -> result: int
         |@effects random, time.sleep, terminal.write
         |_ = sleepMs(1)
         |_ = printLine("seed")
         |result = randomInt()
         |""".stripMargin)
    val pd = load(main)
    assert(pd.builtins.exists(_.name == "sleepMs"))
    assert(pd.builtins.exists(_.name == "randomInt"))
    assert(pd.builtins.exists(_.name == "printLine"))
    assertEquals(pd.flows.map(_.name), List("Main"))
  }

  tmp.test("bundled aggregate runtime import contributes runtime builtins and helper flows") { dir =>
    val main = write(dir, "main.md",
      """|@import std/runtime.md
         |### Flow: Main(path: string) -> result: bool
         |@effects fs.stat
         |result = fsExists(path)
         |""".stripMargin)
    val pd = load(main)
    assert(pd.builtins.exists(_.name == "httpHeader"))
    assert(pd.builtins.exists(_.name == "randomIntBetween"))
    assert(pd.builtins.exists(_.name == "terminalWrite"))
    assert(pd.flows.exists(_.name == "fsExists"))
    assertEquals(pd.flows.last.name, "Main")
  }

  tmp.test("bundled CLI services import includes random runtime") { dir =>
    val main = write(dir, "main.md",
      """|@import std/cli_services.md
         |### Flow: Main() -> result: int
         |@effects random
         |result = randomIntBetween(1, 3)
         |""".stripMargin)
    val pd = load(main)
    assert(pd.builtins.exists(_.name == "randomInt"))
    assert(pd.builtins.exists(_.name == "randomIntBetween"))
  }

  tmp.test("bundled filesystem runtime import contributes structs and builtins") { dir =>
    val main = write(dir, "main.md",
      """|@import std/runtime/fs.md
         |### Flow: Main(path: string) -> result: bool
         |@effects fs.stat
         |stat = fsStat(path)
         |result = stat.exists
         |""".stripMargin)
    val pd = load(main)
    assert(pd.structs.exists(_.name == "FsReadBytesResult"))
    assert(pd.builtins.exists(_.name == "fsReadBytes"))
    assert(pd.builtins.exists(_.name == "fsAppendText"))
    assert(pd.flows.exists(_.name == "fsExists"))
    assertEquals(pd.flows.last.name, "Main")
  }
