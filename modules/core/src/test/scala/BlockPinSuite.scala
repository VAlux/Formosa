import lang.backend.GeneratedArtifact
import lang.model.{Block, BlockDef, FormosaType}
import lang.Port
import testsupport.TestSupport.DummyBackend
import versioning.cas.{BlockOrigin, BlockStorage, CasRepository}

import java.nio.file.{Files, Path}
import java.util.concurrent.{Callable, Executors}
import scala.jdk.CollectionConverters.*

class BlockPinSuite extends munit.FunSuite:
  private val root = FunFixture[Path](_ => Files.createTempDirectory("formosa-pins-"), _ => ())

  private def block(name: String, description: String, code: String): Block =
    val port = Port("x", FormosaType.Int32)
    Block(BlockDef(name, List(port), port, description, Nil), GeneratedArtifact.single(DummyBackend.id, "block.go", code))

  private def storage(root: Path) = BlockStorage(CasRepository(root), DummyBackend)
  private def lock(root: Path) = root.resolve("backends/dummy/lock.json")

  root.test("parallel commits keep every pin"): root =>
    val pool = Executors.newFixedThreadPool(8)
    val names = (1 to 40).map(n => s"block$n")
    try
      val tasks = names.map { name =>
        (() => storage(root).storeBlock(block(name, "same", "code"))): Callable[BlockStorage#StoredBlock]
      }
      pool.invokeAll(tasks.asJava).asScala.foreach(_.get())
    finally pool.shutdown()
    assertEquals(ujson.read(Files.readString(lock(root))).obj.keySet.toSet, names.toSet)

  root.test("undoing an edit restores generated and supplied code"): root =>
    val store = storage(root)
    val generated = block("f", "first", "generated")
    val supplied = block("f", "second", "supplied")
    store.storeBlock(generated)
    store.storeBlock(supplied, origin = BlockOrigin.Supplied)
    store.storeBlock(block("f", "third", "newest"))
    def code(b: Block) = store.tryLoad(b.definition).map(_.artifact.primaryContent)
    assertEquals(code(generated), Some("generated"))
    assertEquals(code(supplied), Some("supplied"))
    assertEquals(code(block("f", "fourth", "")), None)
    assertEquals(store.latestSource("f"), Some("newest"))

  root.test("new code for the same definition replaces the old code"): root =>
    val store = storage(root)
    store.storeBlock(block("f", "same", "old"), origin = BlockOrigin.Supplied)
    store.storeBlock(block("f", "same", "new"))
    assertEquals(store.tryLoad(block("f", "same", "").definition).map(_.artifact.primaryContent), Some("new"))
    val entry = ujson.read(Files.readString(lock(root)))("f")
    assertEquals(entry("origin").str, "generated")
    assert(!entry.obj.contains("previous"))

  root.test("a lock without origins still loads"): root =>
    val store = storage(root)
    val saved = block("f", "same", "code")
    store.storeBlock(saved)
    val json = ujson.read(Files.readString(lock(root)))
    json("f").obj.remove("origin")
    Files.writeString(lock(root), json.render())
    assertEquals(store.tryLoad(saved.definition).map(_.artifact.primaryContent), Some("code"))
    store.storeBlock(block("f", "other", "more"))
    assertEquals(store.tryLoad(saved.definition).map(_.artifact.primaryContent), Some("code"))
