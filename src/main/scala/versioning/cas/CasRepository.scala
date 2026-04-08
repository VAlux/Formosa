package versioning.cas

import lang.{Block, BlockDef, StructDef}
import logging.Logger
import ujson.{Arr, Obj}

import java.nio.file.{FileAlreadyExistsException, Files, Path, StandardCopyOption}
import java.security.MessageDigest
import java.time.Instant
import scala.io.Source
import scala.util.Using

final case class VersionRef(digest: String)
final case class Snapshot(block: Block, metadata: Obj, defHash: String)

/** Content-addressed storage for crystallized blocks and their definition digests.
  *
  * The repository stores generated C by implementation digest while also tracking a separate definition digest derived
  * from the parsed block specification plus dependent struct shapes. That split lets crystallization reuse compiled C
  * only when the user-visible block contract is unchanged.
  */
class CasRepository(private val root: Path):
  private val cas = root.resolve("sha256")
  private val history = root.resolve("history")
  private val lock = root.resolve("lock.json")

  Files.createDirectories(cas)
  Files.createDirectories(history)

  def commit(blockId: String, snapshot: Snapshot): VersionRef =
    val digest = sha256Hex(snapshot)
    val ref = s"sha256:$digest"
    val dir = shardDir(digest)

    Logger.info("cas", s"committing block: $blockId with digest: $digest")

    if !Files.exists(dir) then
      // Write to a sibling temp directory first, then rename atomically so a crash mid-write cannot leave a
      // half-populated shard that would be skipped on the next commit due to the exists() check above.
      Files.createDirectories(dir.getParent)
      val tempDir = dir.resolveSibling(s"${dir.getFileName}.partial")
      Files.createDirectories(tempDir)
      Files.writeString(tempDir.resolve("block.md"), snapshot.block.definition.show())
      Files.writeString(tempDir.resolve("block.c"), snapshot.block.cSource)
      Files.writeString(tempDir.resolve("metadata.json"), snapshot.metadata.render(2))
      try Files.move(tempDir, dir, StandardCopyOption.ATOMIC_MOVE)
      catch case _: FileAlreadyExistsException => () // concurrent commit; our copy is redundant

    appendHistory(blockId, ref, snapshot)
    pin(blockId, ref, snapshot.defHash)
    VersionRef(ref)

  def versions(blockId: String): List[(String, String)] =
    Using(Source.fromFile(history.resolve(s"$blockId.log").toUri)) { file =>
      file
        .getLines()
        .map { line =>
          val json = ujson.read(line)
          (json("ref").str, json("timestamp").str)
        }
        .toList
    }.getOrElse(List.empty)

  def pinned(blockId: String): Option[String] =
    pinnedEntry(blockId).map(_._1)

  /** Returns `(ref, defHash)` for the pinned version, if any. Handles old lock entries that stored only a ref string
    * (defHash will be empty).
    */
  def pinnedEntry(blockId: String): Option[(String, String)] =
    if !Files.exists(lock) then None
    else
      ujson
        .read(Files.readString(lock))
        .obj
        .get(blockId)
        .map:
          case v if v.isInstanceOf[ujson.Str] => (v.str, "")
          case v                              => (v("ref").str, v("defHash").str)

  /** Computes the digest used for cache invalidation from the parsed block definition and dependent structs. */
  def defDigest(blockDef: BlockDef, structs: List[StructDef] = Nil): String =
    val structsJson = Arr
      .from(structs.map { s =>
        Obj(
          "name" -> s.name,
          "fields" -> Arr.from(s.fields.map(f => Obj("n" -> f.name, "t" -> f.tpe.render)))
        )
      })
      .render()
    sha256Hex((normalizeBlock(blockDef) + structsJson).getBytes("UTF-8"))

  def loadC(ref: String): String =
    val digest = ref.stripPrefix("sha256:")
    Files.readString(shardDir(digest).resolve("block.c"))

  private def pin(blockId: String, ref: String, defHash: String): Unit =
    val json = if Files.exists(lock) then ujson.read(Files.readString(lock)) else Obj()
    json(blockId) = Obj("ref" -> ref, "defHash" -> defHash)
    Files.writeString(lock, json.render(2))

  private def appendHistory(blockId: String, ref: String, s: Snapshot): Unit =
    val cBytes = s.block.cSource.getBytes("UTF-8")
    val line = Obj(
      "ref" -> ref,
      "timestamp" -> Instant.now.toString,
      "c" -> Obj("size" -> cBytes.length, "sha256" -> sha256Hex(cBytes)),
      "toolchain" -> s.metadata("toolchain")
    ).render()
    val f = history.resolve(s"$blockId.log")
    Files.writeString(f, line + "\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND)

  private def shardDir(digest: String): Path =
    cas.resolve(digest.substring(0, 2)).resolve(digest.substring(2, 4)).resolve(digest)

  /** Hashes the full crystallized snapshot, including both the normalized definition and emitted C source. */
  private def sha256Hex(s: Snapshot): String =
    val md = MessageDigest.getInstance("SHA-256")
    md.update(normalizeBlock(s.block.definition).getBytes("UTF-8"))
    md.update(s.block.cSource.getBytes("UTF-8"))
    bytesToHex(md.digest)

  private def sha256Hex(bytes: Array[Byte]): String =
    val md = MessageDigest.getInstance("SHA-256")
    md.update(bytes)
    bytesToHex(md.digest)

  private def bytesToHex(bs: Array[Byte]): String =
    bs.map(b => f"$b%02x").mkString

  /** Normalizes the parsed block definition into the stable JSON payload used for digesting.
    *
    * Description text is taken directly from the parsed [[BlockDef]], so parser changes that affect which instruction
    * lines are captured also affect cache invalidation behavior.
    */
  private def normalizeBlock(b: BlockDef): String =
    Obj(
      "name" -> b.name,
      "inputs" -> Arr.from(b.inputs.map(p => Obj("n" -> p.name, "t" -> p.tpe.render))),
      "output" -> Obj("n" -> b.output.name, "t" -> b.output.tpe.render),
      "desc" -> b.description.trim,
      "examples" -> Arr.from(b.examples.map(e => Obj("args" -> e.args, "exp" -> e.value)))
    ).render()
