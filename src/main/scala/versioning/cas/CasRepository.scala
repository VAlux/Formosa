package versioning.cas

import lang.{Block, BlockDef}
import ujson.{Arr, Obj}

import java.nio.file.{Files, Path}
import java.security.MessageDigest
import java.time.Instant
import scala.io.Source
import scala.util.Using

final case class VersionRef(digest: String)
final case class Snapshot(block: Block, metadata: Obj)

class CasRepository(private val root: Path):
  private val cas = root.resolve("sha256")
  private val history = root.resolve("history")
  private val lock = root.resolve("lock.json")

  Files.createDirectories(cas)
  Files.createDirectories(history)

  def commit(blockId: String, snapshot: Snapshot): VersionRef =
    val digest = sha256Hex(snapshot)
    val ref = s"sha256:$digest"
    val dir: Path = shardDir(digest)

    println(s"committing block: $blockId with digest: $digest")

    if !Files.exists(dir) then
      Files.createDirectories(dir)
      Files.writeString(dir.resolve("block.md"), snapshot.block.show())
      Files.writeString(dir.resolve("block.wat"), snapshot.block.wat)
      Files.write(dir.resolve("block.wasm"), snapshot.block.wasmBytes)
      Files.writeString(dir.resolve("metadata.json"), snapshot.metadata.render(2))

    appendHistory(blockId, ref, snapshot)
    pin(blockId, ref)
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
    }.getOrElse(List.empty[(String, String)])

  private def pin(blockId: String, ref: String): Unit =
    val json = if Files.exists(lock) then ujson.read(Files.readString(lock)) else Obj()
    json(blockId) = ref
    Files.writeString(lock, json.render(2))

  def pinned(blockId: String): Option[String] =
    if !Files.exists(lock) then None
    else ujson.read(Files.readString(lock)).obj.get(blockId).map(_.str)

  def loadWasm(ref: String): Array[Byte] =
    val digest = ref.stripPrefix("sha256:")
    Files.readAllBytes(shardDir(digest).resolve("block.wasm"))

  private def appendHistory(blockId: String, ref: String, s: Snapshot): Unit =
    val line = Obj(
      "ref" -> ref,
      "timestamp" -> Instant.now.toString,
      "wat" -> Obj("size" -> s.block.wat.length, "sha256" -> sha256Hex(s.block.wat.getBytes("UTF-8"))),
      "wasm" -> Obj("size" -> s.block.wasmBytes.length, "sha256" -> sha256Hex(s.block.wasmBytes)),
      "toolchain" -> s.metadata("toolchain")
    ).render()
    val f = history.resolve(s"$blockId.log")
    Files.writeString(f, line + "\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND)

  private def shardDir(digest: String): Path =
    val p1 = digest.substring(0, 2)
    val p2 = digest.substring(2, 4)
    cas.resolve(p1).resolve(p2).resolve(digest)

  private def sha256Hex(s: Snapshot): String =
    val md = MessageDigest.getInstance("SHA-256")
    md.update(normalizeBlock(s.block.definition).getBytes("UTF-8"))
    md.update(s.block.wat.getBytes("UTF-8"))
    md.update(s.block.wasmBytes)
    bytesToHex(md.digest)

  private def sha256Hex(bytes: Array[Byte]): String =
    val md = MessageDigest.getInstance("SHA-256")
    md.update(bytes)
    bytesToHex(md.digest)

  private def bytesToHex(bs: Array[Byte]) =
    bs.map(b => f"$b%02x").mkString

  // stable textual form (avoid whitespace diffs in digest)
  private def normalizeBlock(b: BlockDef): String =
    Obj(
      "name" -> b.name,
      "inputs" -> Arr.from(b.inputs.map(p => Obj("n" -> p.name, "t" -> p.tpe))),
      "output" -> Obj("n" -> b.output.name, "t" -> b.output.tpe),
      "desc" -> b.description.trim,
      "examples" -> Arr.from(b.examples.map(e => Obj("args" -> e.args, "exp" -> e.value)))
    ).render()
