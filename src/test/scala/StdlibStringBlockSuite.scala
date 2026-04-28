import lang.compiler.ClangCompiler
import lang.{ImportResolver, StdlibBundle}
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
      StdlibBundle.tryLoadBlock(blockDef, program.structs).map(_.cSource).getOrElse(fail("expected bundled concatString"))
    finally
      Files.deleteIfExists(main)
      Files.deleteIfExists(tempDir)

  test("bundled concatString handles null inputs and repeated reuse of prior results"):
    val harness =
      """#include <stdio.h>
        |#include <string.h>
        |
        |const char* concatString(const char* left, const char* right);
        |
        |static int expectString(const char* label, const char* actual, const char* expected) {
        |  if (strcmp(actual, expected) != 0) {
        |    fprintf(stderr, "%s: expected '%s' but got '%s'\n", label, expected, actual);
        |    return 0;
        |  }
        |  return 1;
        |}
        |
        |int main(void) {
        |  const char* current = concatString(NULL, NULL);
        |  if (!expectString("null-both", current, "")) return 1;
        |
        |  current = concatString(NULL, "seed");
        |  if (!expectString("null-left", current, "seed")) return 1;
        |
        |  char expected[256];
        |  strcpy(expected, "seed");
        |
        |  for (int i = 0; i < 32; ++i) {
        |    char suffix[3] = { '-', (char)('a' + (i % 26)), '\0' };
        |    current = concatString(current, suffix);
        |    strcat(expected, suffix);
        |    if (!expectString("growth", current, expected)) return 1;
        |  }
        |
        |  current = concatString("[", current);
        |  if (!expectString("reuse-right", current, "[seed-a-b-c-d-e-f-g-h-i-j-k-l-m-n-o-p-q-r-s-t-u-v-w-x-y-z-a-b-c-d-e-f")) return 1;
        |
        |  return 0;
        |}
        |""".stripMargin

    val result = ClangCompiler.compileAndRun(
      List(
        "concatString.c" -> bundledConcatStringSource(),
        "harness.c" -> harness
      ),
      "clang"
    )

    assert(result.success, s"stdout: ${result.stdout}\nstderr: ${result.stderr}")

  test("bundled concatString grows beyond legacy fixed buffers"):
    val harness =
      """#include <stdio.h>
        |#include <string.h>
        |
        |const char* concatString(const char* left, const char* right);
        |
        |int main(void) {
        |  char left[1501];
        |  char right[1501];
        |  memset(left, 'a', sizeof(left) - 1);
        |  memset(right, 'b', sizeof(right) - 1);
        |  left[sizeof(left) - 1] = '\0';
        |  right[sizeof(right) - 1] = '\0';
        |
        |  const char* combined = concatString(left, right);
        |  size_t length = strlen(combined);
        |  if (length != 3000) {
        |    fprintf(stderr, "expected length 3000 but got %zu\n", length);
        |    return 1;
        |  }
        |  if (combined[0] != 'a' || combined[1499] != 'a' || combined[1500] != 'b' || combined[2999] != 'b') {
        |    fprintf(stderr, "combined string contents were corrupted\n");
        |    return 1;
        |  }
        |  return 0;
        |}
        |""".stripMargin

    val result = ClangCompiler.compileAndRun(
      List(
        "concatString.c" -> bundledConcatStringSource(),
        "harness.c" -> harness
      ),
      "clang"
    )

    assert(result.success, s"stdout: ${result.stdout}\nstderr: ${result.stderr}")
