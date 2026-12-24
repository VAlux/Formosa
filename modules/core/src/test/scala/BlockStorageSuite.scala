import http.TokenUsage
import lang.Port
import lang.backend.GeneratedArtifact
import lang.compiler.{CrystallizationBlockOrigin, CrystallizationBlockReport, CrystallizationLlmStats}
import lang.model.{Block, BlockDef, EffectSet, FormosaType}
import testsupport.TestSupport.DummyBackend
import versioning.cas.{BlockStorage, CasRepository}

import java.nio.file.Files

class BlockStorageSuite extends munit.FunSuite:

  private def block(name: String): Block =
    Block(
      definition = BlockDef(
        name = name,
        inputs = List(Port("x", FormosaType.Int32)),
        output = Port("result", FormosaType.Int32),
        description = s"block $name",
        tests = Nil,
        inferredEffects = EffectSet.empty
      ),
      artifact = GeneratedArtifact.single(DummyBackend.id, "block.go",
        s"""package main
           |
           |func $name(x int32) int32 {
           |  return x + 1
           |}
           |""".stripMargin)
    )

  test("stores llm usage in metadata and history"):
    val root = Files.createTempDirectory("formosa-block-storage-")
    val storage = BlockStorage(CasRepository(root), DummyBackend)
    val stored = storage.storeBlock(
      block = block("add1"),
      report = Some(
        CrystallizationBlockReport(
          blockName = "add1",
          origin = CrystallizationBlockOrigin.Generated,
          attempts = 3,
          usage = TokenUsage(40, 12, 5),
          llm = Some(
            CrystallizationLlmStats(
              provider = "openai-compatible",
              model = "gpt-5.4",
              temperature = 0.2,
              attempts = 3,
              usage = TokenUsage(40, 12, 5)
            )
          )
        )
      )
    )

    val digest = stored.versionRef.digest.stripPrefix("sha256:")
    val shardDir = root.resolve("backends").resolve("dummy").resolve("sha256").resolve(digest.substring(0, 2)).resolve(digest.substring(2, 4)).resolve(digest)
    val metadataJson = ujson.read(Files.readString(shardDir.resolve("metadata.json")))
    val historyLine = Files.readAllLines(root.resolve("backends").resolve("dummy").resolve("history").resolve("add1.log")).get(0)
    val historyJson = ujson.read(historyLine)

    assertEquals(metadataJson("toolchain")("go").str, "system")
    assertEquals(metadataJson("llm")("provider").str, "openai-compatible")
    assertEquals(metadataJson("llm")("attempts").num.toInt, 3)
    assertEquals(metadataJson("llm")("usage")("inputTokens").num.toInt, 40)
    assertEquals(metadataJson("llm")("usage")("outputTokens").num.toInt, 12)
    assertEquals(metadataJson("llm")("usage")("reasoningTokens").num.toInt, 5)
    assertEquals(metadataJson("llm")("usage")("totalTokens").num.toInt, 52)

    assertEquals(historyJson("ref").str, stored.versionRef.digest)
    assertEquals(historyJson("llm")("model").str, "gpt-5.4")
    assertEquals(historyJson("llm")("usage")("reasoningTokens").num.toInt, 5)
