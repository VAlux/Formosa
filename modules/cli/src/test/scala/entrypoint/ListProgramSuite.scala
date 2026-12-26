package entrypoint

import backend.go.GoBackend
import lang.parser.Parser
import testsupport.TestSupport.unwrap

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.file.{Files, Path}

class ListProgramSuite extends munit.FunSuite:
  private def run(dir: Path, args: String*): (Int, String) =
    val out = ByteArrayOutputStream()
    val stream = PrintStream(out)
    val exit = Console.withOut(stream)(Console.withErr(stream) {
      Main.run(args.toArray, () => fail("Provider settings are not needed"), dir.resolve(".formosa"))
    })
    exit.value -> out.toString("UTF-8")

  private def write(dir: Path, name: String, text: String): String = Files.writeString(dir.resolve(name), text).toString

  test("block code can change its arguments without changing the caller's lists"):
    val dir = Files.createTempDirectory("formosa-lists-")
    val main = write(
      dir,
      "main.fz",
      """struct Hand
        |  cards: list<int>
        |  piles: list<list<int>>
        |
        |struct Saved
        |  @derives json as savedToJson, savedFromJson
        |  hand: Hand
        |  names: list<string>
        |
        |block sorted(xs: list<int>) -> list<int>
        |  Return ${xs} from low to high.
        |
        |  test three
        |    expect sorted([3, 1, 2]) == [1, 2, 3]
        |  test keeps its argument
        |    xs = list<int>[2, 1]
        |    expect sorted(xs) != xs
        |    expect sorted([]) == []
        |    expect sorted(xs.map(x => x * 2).take(1) + [xs[0], xs.length]) == [2, 2, 4]
        |
        |block tidy(hand: Hand) -> Hand
        |  Sort the cards and every pile.
        |
        |flow check(xs: list<int>) -> out: string
        |  hand = {cards: xs, piles: [xs, []]}
        |  low = sorted(xs)
        |  clean = tidy(hand)
        |  text = savedToJson({hand: clean, names: []})
        |  back = savedFromJson(text)
        |  same = savedToJson(back.value) == text
        |  out = f"{xs[0]} {low[0]} {hand.cards[0]}{hand.piles[0][0]} {same} {text}"
        |
        |  test values stay apart
        |    expect check([3, 1]) == "3 1 33 true {\"hand\":{\"cards\":[1,3],\"piles\":[[1,3],[]]},\"names\":[]}"
        |    expect savedFromJson("{\"hand\":{\"cards\":null,\"piles\":[]},\"names\":[]}").ok == false
        |
        |flow Main(n: int) -> out: list<list<int>>
        |  var all = list<list<int>>[]
        |  for x in 0..n:
        |    all := all + [sorted(list<int>[x, 0])]
        |  out = all
        |""".stripMargin
    )
    val sort = (name: String) =>
      s"for i := range $name { for j := i; j > 0 && $name[j-1] > $name[j]; j-- { $name[j-1], $name[j] = $name[j], $name[j-1] } }"
    val sorted = write(dir, "sorted.go", s"func sorted(xs []int32) []int32 { ${sort("xs")}; if len(xs) == 0 { return nil }; return xs }")
    // Returning nil lists checks that JSON still has empty lists.
    val tidy = write(
      dir,
      "tidy.go",
      s"func tidy(hand Hand) Hand { ${sort("hand.Cards")}; for _, p := range hand.Piles { ${sort("p")} }; hand.Piles[1] = nil; return hand }"
    )
    val (stored, listing) = run(dir, "implement", main, s"sorted=$sorted")
    assertEquals(stored, 0, listing)
    // Main doesn't reach this block, so the library view stores it.
    val library = write(dir, "library.fz", Files.readString(Path.of(main)).split("\nflow Main").head + "\n")
    val (kept, output) = run(dir, "implement", library, s"tidy=$tidy")
    assertEquals(kept, 0, output)
    val core = Core((_, _) => fail("no model calls"), 10, false, GoBackend, formosaBaseDir = dir.resolve(".formosa"))
    unwrap(GoBackend.testRunner.run(core)(unwrap(Parser.parseProgramDef(Path.of(library)))))
    val (built, build) = run(dir, "build", main)
    assertEquals(built, 0, build)
    val program = dir.resolve(".formosa/build/go/main").toString
    assertEquals(scala.sys.process.Process(Seq(program, "3")).!!.trim, "[[0, 0], [0, 1], [0, 2]]")

  test("proofs accept the length of an array and reject lists"):
    val dir = Files.createTempDirectory("formosa-lists-")
    val main = write(
      dir,
      "main.fz",
      """flow last(xs: [int: 3]) -> out: int
        |  @ensures result == xs[2]
        |  out = xs[xs.length - 1]
        |
        |flow size(xs: [int: 3]) -> out: int
        |  @ensures result >= 0
        |  out = list<int>[1, 2].map(x => x).length
        |""".stripMargin
    )
    val (proven, text) = run(dir, "verify", main, "--flow", "last")
    assertEquals(proven, 0, text)
    val (rejected, reason) = run(dir, "verify", main, "--flow", "size")
    assertEquals(rejected, 1)
    assert(reason.contains("Unsupported verification of 'size' (lists)"), reason)
