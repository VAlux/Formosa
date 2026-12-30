package entrypoint

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.file.{Files, Path}
import scala.sys.process.*

class ModuleCliSuite extends munit.FunSuite:
  private class Project:
    val dir: Path = Files.createTempDirectory("formosa-module-cli-")
    val base: Path = dir.resolve(".formosa")
    def write(name: String, text: String): String = Files.writeString(dir.resolve(name), text.stripMargin).toString
    def run(args: String*): (Int, String) =
      val out, err = ByteArrayOutputStream()
      val exit = Console.withOut(PrintStream(out))(Console.withErr(PrintStream(err)) {
        Main.run(args.toArray, () => config.FormosaConfig.Settings(), base)
      })
      exit.value -> (out.toString("UTF-8") + err.toString("UTF-8"))
    def ok(args: String*): String =
      val (exit, output) = run(args*)
      assertEquals(exit, 0, output)
      output
    def binary(args: String*): String = (base.resolve("build/go/main").toString +: args).!!.trim

  /** Two modules and the program declare the same names. Locals look like the Go names of the modules. */
  private def program(p: Project): String =
    p.write(
      "words.fz",
      """@module words
        |@import std/foundation/string.fz
        |enum Kind
        |  Short
        |  Long
        |struct Size
        |  value: int
        |  kind: Kind
        |flow length(text: string) -> n: int
        |  n = characters(text).filter(c => c == " ").length + 1
        |  test two
        |    expect length("a b") == 2
        |flow measure(text: string) -> size: Size
        |  n = length(text)
        |  size = {value: n, kind: if n < 3 then Kind.Short else Kind.Long}
        |  test short
        |    expect measure("a b").kind == Kind.Short"""
    )
    p.write(
      "pages.fz",
      """@module pages
        |struct Size
        |  value: int
        |flow length(text: string) -> n: int
        |  n = 1
        |  test one
        |    expect length("a b") == 1
        |flow measure(text: string) -> size: Size
        |  size = {value: length(text)}"""
    )
    p.write(
      "words.go",
      "import \"strings\"\nfunc words_length(text string) int32 { return int32(len(strings.Fields(text))) }"
    )
    p.write(
      "main.fz",
      """@import std/strings.fz
        |@import words.fz
        |@import pages.fz
        |
        |struct Size
        |  value: string
        |
        |flow length(text: string) -> n: int
        |  n = 1000
        |
        |flow kindText(kind: words.Kind) -> s: string
        |  s =
        |    kind match
        |      case Short: "short"
        |      case Long: "long"
        |
        |flow Main(text: string) -> s: string
        |  words_length = words.length(text)
        |  strings_length = strings.length(text) + words.length(text)
        |  size = words.measure(text)
        |  own: Size = {value: kindText(size.kind)}
        |  total = length(text) + pages.measure(text).value
        |  s = f"{words_length} {strings_length} {own.value} {total}"
        |  test all lengths
        |    expect Main("a b é") == "3 8 long 1001"
        |"""
    )

  test("modules with the same names link into one program"):
    val p = Project()
    val main = program(p)
    p.ok("test", main)
    p.ok("build", main)
    assertEquals(p.binary("a b é"), "3 8 long 1001")

  test("reports and impact use full names"):
    val p = Project()
    val main = program(p)
    val names = ujson.read(p.ok("report", main, "--json"))("callables").arr.map(_("name").str).toSet
    assert(
      Set("words.length", "words.measure", "pages.length", "strings.length", "length", "Main").subsetOf(names),
      names
    )
    p.ok("snapshot", main)
    val words = p.dir.resolve("words.fz")
    Files.writeString(words, Files.readString(words).replace("n < 3", "n < 5"))
    val impact = ujson.read(p.ok("impact", main, "--json"))
    assertEquals(impact("changes").arr.map(_("name").str).toList, List("words.measure"))
    val review = impact("review").arr.map(_("name").str).toSet
    assert(review("Main") && !review.exists(_.startsWith("pages.")), impact.render(2))

  test("adding a function to a module leaves the program alone"):
    val p = Project()
    val main = program(p)
    p.ok("snapshot", main)
    val words = p.dir.resolve("words.fz")
    Files.writeString(words, Files.readString(words) + "\nflow kindText(n: int) -> r: int\n  r = n\n")
    p.ok("build", main)
    val impact = ujson.read(p.ok("impact", main, "--json"))
    assertEquals(impact("changes").arr.map(_("name").str).toList, List("words.kindText"))
