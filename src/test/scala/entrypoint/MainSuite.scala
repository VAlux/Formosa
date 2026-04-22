package entrypoint

import java.nio.file.Paths

class MainSuite extends munit.FunSuite:

  test("validateProgramPath returns a user-facing error for a missing program file"):
    val missingPath = Paths.get("examples", "does-not-exist.md")

    val result = Main.validateProgramPath(missingPath)

    assertEquals(
      result,
      Left(s"Program file not found: ${missingPath.toAbsolutePath.normalize()}")
    )
