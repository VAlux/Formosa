import http.{ChatMessage, CompletionClient, CompletionResult, TokenUsage}
import lang.StdlibBundler
import logging.Logger
import versioning.cas.{BlockStorage, CasRepository}

import java.nio.file.{Files, Path}
import scala.concurrent.ExecutionContext

class StdlibBundlerSuite extends munit.FunSuite:

  private val stubClient = new CompletionClient:
    override def complete(messages: Seq[ChatMessage], temperature: Double): CompletionResult =
      fail("Completion client should not be used while bundling pre-bundled stdlib blocks")

  test("records nested foundation module paths in the bundled manifest"):
    Logger.setLevel(Logger.Level.Error)

    val tempDir = Files.createTempDirectory("formosa-stdlib-bundler-")
    val bundledDir = tempDir.resolve("bundled")
    val storage = new BlockStorage(new CasRepository(tempDir.resolve("cas")))
    val bundler = new StdlibBundler(
      storage,
      new lang.compiler.LLMCompiler(stubClient),
      buildDir = None,
      timeoutSeconds = 5
    )

    given ExecutionContext = ExecutionContext.global
    bundler.bundle(Path.of("src", "main", "resources", "stdlib"), bundledDir)

    val manifest = ujson.read(Files.readString(bundledDir.resolve("manifest.json")))
    val modules = manifest("blocks").arr.map(block => block("name").str -> block("module").str).toMap

    assertEquals(modules("inc"), "foundation/int.md")
    assertEquals(modules("concatString"), "foundation/string.md")
    assertEquals(modules("eqString"), "foundation/string.md")
    assert(Files.exists(bundledDir.resolve("blocks").resolve("inc.go")))
