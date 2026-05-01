import lang.compiler.GoToolchain
import lang.ImportResolver
import _root_.backend.go.GoStdlibBundle
import testsupport.TestSupport.*

import java.nio.file.Files

class StdlibStringBlockSuite extends munit.FunSuite:

  private def bundledConcatStringSource(): String =
    val tempDir = Files.createTempDirectory("formosa-stdlib-concat-")
    val main = tempDir.resolve("main.md")

    try
      Files.writeString(
        main,
        """@import std/foundation.md
          |### Flow: Main() -> result: string
          |result = concatString("a", "b")
          |""".stripMargin
      )

      val program = unwrap(ImportResolver.load(main))
      val blockDef = program.blocks.find(_.name == "concatString").getOrElse(fail("expected stdlib concatString block"))
      GoStdlibBundle.tryLoadBlock(blockDef, program.structs).map(_.goSource).getOrElse(fail("expected bundled concatString"))
    finally
      Files.deleteIfExists(main)
      Files.deleteIfExists(tempDir)

  test("bundled concatString handles empty inputs and repeated reuse of prior results"):
    val harness =
      """package main
        |
        |import (
        |  "fmt"
        |  "os"
        |)
        |
        |func expectString(label string, actual string, expected string) bool {
        |  if actual != expected {
        |    fmt.Fprintf(os.Stderr, "%s: expected '%s' but got '%s'\n", label, expected, actual)
        |    return false
        |  }
        |  return true
        |}
        |
        |func main() {
        |  current := concatString("", "")
        |  if !expectString("empty-both", current, "") { os.Exit(1) }
        |
        |  current = concatString("", "seed")
        |  if !expectString("empty-left", current, "seed") { os.Exit(1) }
        |
        |  expected := "seed"
        |
        |  for i := 0; i < 32; i++ {
        |    suffix := fmt.Sprintf("-%c", 'a' + rune(i % 26))
        |    current = concatString(current, suffix)
        |    expected = expected + suffix
        |    if !expectString("growth", current, expected) { os.Exit(1) }
        |  }
        |
        |  current = concatString("[", current)
        |  if !expectString("reuse-right", current, "[seed-a-b-c-d-e-f-g-h-i-j-k-l-m-n-o-p-q-r-s-t-u-v-w-x-y-z-a-b-c-d-e-f") { os.Exit(1) }
        |}
        |""".stripMargin

    val result = GoToolchain.compileAndRun(
      List(
        "concatString.go" -> bundledConcatStringSource(),
        "harness.go" -> harness
      ),
      "go"
    )

    assert(result.success, s"stdout: ${result.stdout}\nstderr: ${result.stderr}")

  test("bundled concatString grows beyond legacy fixed buffers"):
    val harness =
      """package main
        |
        |import (
        |  "fmt"
        |  "os"
        |  "strings"
        |)
        |
        |func main() {
        |  left := strings.Repeat("a", 1500)
        |  right := strings.Repeat("b", 1500)
        |  combined := concatString(left, right)
        |  if len(combined) != 3000 {
        |    fmt.Fprintf(os.Stderr, "expected length 3000 but got %d\n", len(combined))
        |    os.Exit(1)
        |  }
        |  if combined[0] != 'a' || combined[1499] != 'a' || combined[1500] != 'b' || combined[2999] != 'b' {
        |    fmt.Fprintln(os.Stderr, "combined string contents were corrupted")
        |    os.Exit(1)
        |  }
        |}
        |""".stripMargin

    val result = GoToolchain.compileAndRun(
      List(
        "concatString.go" -> bundledConcatStringSource(),
        "harness.go" -> harness
      ),
      "go"
    )

    assert(result.success, s"stdout: ${result.stdout}\nstderr: ${result.stderr}")
