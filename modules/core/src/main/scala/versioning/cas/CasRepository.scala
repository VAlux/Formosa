package versioning.cas

import lang.backend.{BackendId, GeneratedArtifact, GeneratedFile}
import lang.model.flow.Flow.StructDef
import lang.model.{Block, BlockDef}
import lang.verification.Inspection
import logging.Logger
import ujson.Obj

import java.nio.file.{FileAlreadyExistsException, Files, Path, StandardCopyOption}
import java.security.MessageDigest
import java.time.Instant
import scala.io.Source
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.control.NonFatal

final case class VersionRef(digest: String)
final case class Snapshot(block: Block, metadata: BlockVersionMetadata, defHash: String, proof: Option[Obj] = None)

/** Content-addressed storage for crystallized blocks and their definition digests.
  *
  * The repository stores generated Go by implementation digest while also tracking a separate definition digest derived
  * from the parsed block specification plus dependent struct shapes. That split lets crystallization reuse generated Go
  * only when the user-visible block contract is unchanged.
  */
class CasRepository(private val root: Path):
  private def backendRoot(backendId: String): Path = root.resolve("backends").resolve(backendId)
  private def cas(backendId: String): Path = backendRoot(backendId).resolve("sha256")
  private def history(backendId: String): Path = backendRoot(backendId).resolve("history")
  private def lock(backendId: String): Path = backendRoot(backendId).resolve("lock.json")

  def commit(backendId: String, blockId: String, snapshot: Snapshot): VersionRef =
    Files.createDirectories(cas(backendId))
    Files.createDirectories(history(backendId))
    val digest = sha256Hex(snapshot.block)
    val ref = s"sha256:$digest"
    val dir = shardDir(backendId, digest)

    Logger.info("cas", s"committing block: $blockId for backend '$backendId' with digest: $digest")

    if !Files.exists(dir) then
      // Write to a sibling temp directory first, then rename atomically so a crash mid-write cannot leave a
      // half-populated shard that would be skipped on the next commit due to the exists() check above.
      Files.createDirectories(dir.getParent)
      val tempDir = dir.resolveSibling(s"${dir.getFileName}.partial")
      Files.createDirectories(tempDir)
      Files.writeString(tempDir.resolve("block.txt"), snapshot.block.definition.show())
      writeArtifact(tempDir, snapshot.block.artifact)
      Files.writeString(tempDir.resolve("metadata.json"), snapshot.metadata.asJson.render(2))
      try Files.move(tempDir, dir, StandardCopyOption.ATOMIC_MOVE)
      catch case _: FileAlreadyExistsException => () // concurrent commit; our copy is redundant

    val proofId = snapshot.proof.map { evidence =>
      val text = Obj("artifact" -> ref, "evidence" -> evidence).render()
      val id = sha256Hex(text.getBytes("UTF-8"))
      val proofs = Files.createDirectories(dir.resolve("proofs"))
      Files.writeString(proofs.resolve(s"$id.json"), text)
      id
    }
    appendHistory(backendId, blockId, ref, snapshot)
    pin(backendId, blockId, ref, snapshot.defHash, proofId)
    VersionRef(ref)

  private def pin(backendId: String, blockId: String, ref: String, defHash: String, proofId: Option[String]): Unit =
    val lockPath = lock(backendId)
    Files.createDirectories(lockPath.getParent)
    val json = if Files.exists(lockPath) then ujson.read(Files.readString(lockPath)) else Obj()
    json(blockId) = Obj("ref" -> ref, "defHash" -> defHash)
    proofId.foreach(id => json(blockId)("proof") = id)
    Files.writeString(lockPath, json.render(2))

  /** Resolve the artifact and proof from the same pin. Missing, stale or corrupt records are cache misses. */
  private[cas] def verifiedEntry(
      backendId: String,
      blockId: String,
      definitionHash: => String
  ): Option[(GeneratedArtifact, ujson.Value)] =
    inspectVerifiedEntry(backendId, blockId, definitionHash).toOption

  private[cas] def inspectVerifiedEntry(
      backendId: String,
      blockId: String,
      definitionHash: => String,
      definition: Option[BlockDef] = None
  ): Inspection[(GeneratedArtifact, ujson.Value)] =
    import Inspection.*
    try
      val path = lock(backendId)
      if Files.notExists(path) then return Missing("No cache lock")
      val pin = ujson.read(Files.readString(path)).obj.get(blockId) match
        case None        => return Missing("No pinned artifact")
        case Some(value) => value
      if pin.strOpt.isDefined then return Missing("Legacy implementation has no proof record")
      val ref = pin("ref").str
      if !ref.matches("sha256:[0-9a-f]{64}") then return Corrupt("Invalid artifact reference")
      if !pin.obj.contains("proof") then
        return Missing("Cached implementation has no proof record")
      val id = pin("proof").str
      if !id.matches("[0-9a-f]{64}") then return Corrupt("Invalid proof reference")
      if pin("defHash").str != definitionHash then return Stale("Block definition or signature changed")
      val dir = shardDir(backendId, ref.stripPrefix("sha256:"))
      val proofPath = dir.resolve("proofs").resolve(s"$id.json")
      if Files.notExists(proofPath) then return Missing("Pinned proof record is missing")
      val bytes = Files.readAllBytes(proofPath)
      if sha256Hex(bytes) != id then return Corrupt("Proof digest mismatch")
      val record = ujson.read(bytes)
      if record("artifact").str != ref then return Corrupt("Proof references a different artifact")
      val artifact = readArtifact(dir)
      if definition.exists(b => sha256Hex(Block(b, artifact)) != ref.stripPrefix("sha256:")) then
        Corrupt("Artifact digest mismatch")
      else Matching(artifact -> record("evidence"))
    catch
      case _: java.nio.file.NoSuchFileException => Missing("Pinned artifact or proof file is missing")
      case NonFatal(_) => Corrupt("Could not read or decode the cache lock, proof or artifact")

  private def appendHistory(backendId: String, blockId: String, ref: String, s: Snapshot): Unit =
    val artifactBytes = s.block.artifact.files.map(_.content.getBytes("UTF-8").length).sum
    val line = Obj(
      "ref" -> ref,
      "timestamp" -> Instant.now.toString,
      "backend" -> backendId,
      "artifact" -> Obj("size" -> artifactBytes),
      "toolchain" -> s.metadata.toolchain.asJson
    )
    s.metadata.llm.foreach(llm => line("llm") = llm.asJson)
    val f = history(backendId).resolve(s"$blockId.log")
    Files.createDirectories(f.getParent)
    Files.writeString(
      f,
      line.render() + "\n",
      java.nio.file.StandardOpenOption.CREATE,
      java.nio.file.StandardOpenOption.APPEND
    )

  private def sha256Hex(bytes: Array[Byte]): String =
    val md = MessageDigest.getInstance("SHA-256")
    md.update(bytes)
    bytesToHex(md.digest)

  private def shardDir(backendId: String, digest: String): Path =
    cas(backendId).resolve(digest.substring(0, 2)).resolve(digest.substring(2, 4)).resolve(digest)

  /** Hashes the full crystallized snapshot, including both the normalized definition and emitted Go source. */
  private def sha256Hex(block: Block): String =
    val md = MessageDigest.getInstance("SHA-256")
    md.update(normalizeBlock(block.definition).getBytes("UTF-8"))
    block.artifact.files.sortBy(_.path).foreach { file =>
      md.update(file.path.getBytes("UTF-8"))
      md.update(file.content.getBytes("UTF-8"))
    }
    bytesToHex(md.digest)

  private def bytesToHex(bs: Array[Byte]): String =
    bs.map(b => f"$b%02x").mkString

  /** Normalizes the parsed block definition into the stable JSON payload used for digesting.
    *
    * Description text is taken directly from the parsed [[model.BlockDef]], so parser changes that affect which instruction
    * lines are captured also affect cache invalidation behavior.
    */
  private def normalizeBlock(b: BlockDef): String =
    BlockDigests.normalizeBlock(b)

  def versions(backendId: String, blockId: String): List[(String, String)] =
    Using(Source.fromFile(history(backendId).resolve(s"$blockId.log").toUri)) { file =>
      file
        .getLines()
        .map { line =>
          val json = ujson.read(line)
          (json("ref").str, json("timestamp").str)
        }
        .toList
    }.getOrElse(List.empty)

  def pinned(backendId: String, blockId: String): Option[String] =
    pinnedEntry(backendId, blockId).map(_._1)

  /** Returns `(ref, defHash)` for the pinned version, if any. Handles old lock entries that stored only a ref string
    * (defHash will be empty).
    */
  def pinnedEntry(backendId: String, blockId: String): Option[(String, String)] =
    val lockPath = lock(backendId)
    if !Files.exists(lockPath) then None
    else
      ujson
        .read(Files.readString(lockPath))
        .obj
        .get(blockId)
        .map:
          case v if v.isInstanceOf[ujson.Str] => (v.str, "")
          case v                              => (v("ref").str, v("defHash").str)

  /** Computes the digest used for cache invalidation from the parsed block definition and dependent structs. */
  def defDigest(blockDef: BlockDef, structs: List[StructDef] = Nil, backend: lang.backend.LanguageBackend): String =
    BlockDigests.defDigest(blockDef, structs, backend)

  def loadArtifact(ref: String): GeneratedArtifact =
    val digest = ref.stripPrefix("sha256:")
    val candidates = Files
      .walk(root.resolve("backends"))
      .iterator()
      .asScala
      .toList
      .filter(path => Files.isDirectory(path) && path.getFileName.toString == digest)
    val dir = candidates.headOption.getOrElse(throw RuntimeException(s"Missing CAS artifact: $ref"))
    readArtifact(dir)

  private def readArtifact(dir: Path): GeneratedArtifact =
    val manifest = ujson.read(Files.readString(dir.resolve("artifact.json")), false)
    val backendId = BackendId(manifest("backendId").str)
    val primaryPath = manifest("primaryPath").str
    val files = manifest("files").arr.map { file =>
      val relative = file("path").str
      val filesRoot = dir.resolve("files")
      val path = filesRoot.resolve(relative).normalize()
      require(path.startsWith(filesRoot.normalize()), "Artifact file outside the cache entry")
      GeneratedFile(relative, Files.readString(path))
    }.toList
    GeneratedArtifact(backendId, files, primaryPath)

  private def writeArtifact(dir: Path, artifact: GeneratedArtifact): Unit =
    val filesDir = dir.resolve("files")
    Files.createDirectories(filesDir)
    artifact.files.foreach { file =>
      val path = filesDir.resolve(file.path)
      Option(path.getParent).foreach(Files.createDirectories(_))
      Files.writeString(path, file.content)
    }
    Files.writeString(
      dir.resolve("artifact.json"),
      Obj(
        "backendId" -> artifact.backendId.value,
        "primaryPath" -> artifact.primaryPath,
        "files" -> ujson.Arr.from(artifact.files.map(file => Obj("path" -> file.path)))
      ).render(2)
    )
