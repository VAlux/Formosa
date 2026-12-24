package versioning.cas

import lang.backend.{BackendId, GeneratedArtifact, GeneratedFile, LanguageBackend}
import lang.model.{Block, BlockDef}
import lang.verification.{BlockEvidence, BlockImplementation, ConfiguredVerifier, EvidenceState, Inspection}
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

/** Replay uses the exact IR checked against the export, even if cache files change after inspection. */
final case class PortablePins(
    artifacts: Map[String, GeneratedArtifact],
    files: List[GeneratedFile],
    proofs: Map[String, (String, BlockImplementation)]
):
  def inspect(block: BlockDef, verifier: ConfiguredVerifier): BlockEvidence =
    val record = proofs.get(block.name) match
      case None => Inspection.Missing("Cached implementation has no proof record")
      case Some((id, _)) if id != ProofContext.portableId(verifier.configuration) =>
        Inspection.Stale("Verifier configuration changed")
      case Some((_, ir)) => Inspection.Matching(ir)
    BlockEvidence(record)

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

  private final case class Pin(ref: String, definition: String, proof: Option[String]):
    def directory(backendId: String): Path = shardDir(backendId, ref.stripPrefix("sha256:"))

  private def readPin(backendId: String, blockId: String): Inspection[Pin] =
    import Inspection.*
    try
      val path = lock(backendId)
      if Files.notExists(path) then Missing("No cache lock")
      else ujson.read(Files.readString(path)).obj.get(blockId) match
        case None => Missing("No pinned artifact")
        case Some(value) =>
          val pin = Pin(value("ref").str, value("defHash").str, value.obj.get("proof").map(_.str))
          if !pin.ref.matches("sha256:[0-9a-f]{64}") || !pin.definition.matches("[0-9a-f]{64}") then
            Corrupt("Invalid cache pin")
          else Matching(pin)
    catch case NonFatal(_) => Corrupt("Could not read cache pin")

  def references(backendId: String, blockId: String): (Option[String], Option[String]) =
    val pin = readPin(backendId, blockId).toOption
    (pin.map(_.ref), pin.flatMap(_.proof))

  /** All consumers use the same definition, backend and file integrity checks. */
  private def inspectPinned(
      backendId: String, definition: BlockDef, hash: => String
  ): Inspection[(Pin, GeneratedArtifact)] =
    import Inspection.*
    readPin(backendId, definition.name).flatMap { pin =>
      if pin.definition != hash then Stale("Block definition or generation inputs changed")
      else
        try
          val artifact = readArtifact(pin.directory(backendId))
          if artifact.backendId.value != backendId || !artifact.files.exists(_.path == artifact.primaryPath) ||
              "sha256:" + sha256Hex(Block(definition, artifact)) != pin.ref then
            Corrupt("Artifact digest mismatch")
          else Matching(pin -> artifact)
        catch
          case _: java.nio.file.NoSuchFileException => Missing("Pinned artifact is missing")
          case NonFatal(_) => Corrupt("Could not read pinned artifact")
    }

  private[cas] def inspectArtifact(
      backendId: String, definition: BlockDef, hash: => String
  ): Inspection[GeneratedArtifact] =
    inspectPinned(backendId, definition, hash).flatMap((_, artifact) => Inspection.Matching(artifact))

  /** Build a minimal read-only cache. Never copy history, model metadata or unrelated shard contents. Compiler-supplied
    * artifacts stand in for absent or outdated pins. They are pinned in the result, so reopening it needs no fallback.
    */
  def portable(
      backend: LanguageBackend, definitions: List[(BlockDef, String)],
      bundled: BlockDef => Option[GeneratedArtifact] = _ => None
  ): lang.Result[PortablePins] =
    val backendId = backend.id.value
    val pins = Obj()
    val prefix = s"backends/$backendId"
    val sources = List.newBuilder[GeneratedFile]
    val proofs = Map.newBuilder[String, (String, BlockImplementation)]
    val entries = definitions.sortBy(_._1.name).map { (block, hash) =>
      val local = inspectPinned(backendId, block, hash)
      // A corrupt pin is an integrity failure. Never hide it behind the compiler's copy.
      val supplied = Option.when(Set(EvidenceState.Missing, EvidenceState.Stale)(local.state))(block).flatMap(bundled)
      val selected = supplied.fold(local) { artifact =>
        Inspection.Matching(Pin("sha256:" + sha256Hex(Block(block, artifact)), hash, None) -> artifact)
      }
      val entry = selected.flatMap { (pin, artifact) =>
        val path = root.relativize(pin.directory(backendId)).iterator.asScala.mkString("/")
        val value = Obj("ref" -> pin.ref, "defHash" -> hash)
        pins(block.name) = value
        sources += GeneratedFile(s"$path/artifact.json", manifest(artifact).render(2))
        artifact.files.foreach(f => sources += f.copy(path = s"$path/files/${f.path}"))
        pin.proof match
          case None => Inspection.Matching(artifact)
          case Some(_) =>
            inspectProof(pin, backendId).flatMap { proof =>
              // Preserve the recorded solver identity here. Report compares it to the local solver before replay.
              BlockStorage.validate(backend, block, artifact, proof, ir =>
                ProofContext.evidence(ir, hash, proof("verifier").str)).flatMap { implementation =>
                proof("verifier") = ProofContext.portableId(proof("verifier").str)
                proofs += block.name -> (proof("verifier").str, implementation)
                val text = Obj("artifact" -> pin.ref, "evidence" -> proof).render()
                val id = sha256Hex(text.getBytes("UTF-8"))
                value("proof") = id
                sources += GeneratedFile(s"$path/proofs/$id.json", text)
                Inspection.Matching(artifact)
              }
            }
      }
      entry.toOption match
        case Some(artifact) => Right(block.name -> artifact)
        case None => lang.Result.failure(lang.DiagnosticDomain.compiling,
          s"Cannot export pin '${block.name}': ${entry.explanation.getOrElse("invalid evidence")}")
    }
    lang.Result.sequence(entries).map { artifacts =>
      if artifacts.nonEmpty then sources += GeneratedFile(s"$prefix/lock.json", pins.render(2))
      PortablePins(artifacts.toMap, sources.result(), proofs.result())
    }

  private[cas] def inspectVerifiedEntry(
      backendId: String, definition: BlockDef, hash: => String
  ): Inspection[(GeneratedArtifact, ujson.Value)] =
    inspectPinned(backendId, definition, hash).flatMap { (pin, artifact) =>
      inspectProof(pin, backendId).flatMap(proof => Inspection.Matching(artifact -> proof))
    }

  private def inspectProof(pin: Pin, backendId: String): Inspection[ujson.Value] =
    import Inspection.*
    pin.proof match
      case None => Missing("Cached implementation has no proof record")
      case Some(id) if !id.matches("[0-9a-f]{64}") => Corrupt("Invalid proof reference")
      case Some(id) =>
        try
          val bytes = Files.readAllBytes(pin.directory(backendId).resolve("proofs").resolve(s"$id.json"))
          if sha256Hex(bytes) != id then Corrupt("Proof digest mismatch")
          else
            val record = ujson.read(bytes)
            if record("artifact").str != pin.ref || record("evidence")("definition").str != pin.definition then
              Corrupt("Proof differs from the pinned implementation")
            else Matching(record("evidence"))
        catch
          case _: java.nio.file.NoSuchFileException => Missing("Pinned proof record is missing")
          case NonFatal(_) => Corrupt("Could not read proof record")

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
    md.update(BlockDigests.normalizeBlock(block.definition).render().getBytes("UTF-8"))
    block.artifact.files.sortBy(_.path).foreach { file =>
      md.update(file.path.getBytes("UTF-8"))
      md.update(file.content.getBytes("UTF-8"))
    }
    bytesToHex(md.digest)

  private def bytesToHex(bs: Array[Byte]): String =
    bs.map(b => f"$b%02x").mkString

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

  private def readArtifact(dir: Path): GeneratedArtifact =
    val manifest = ujson.read(Files.readString(dir.resolve("artifact.json")), false)
    val backendId = BackendId(manifest("backendId").str)
    val primaryPath = manifest("primaryPath").str
    val files = manifest("files").arr.map { file =>
      val relative = file("path").str
      val filesRoot = dir.resolve("files")
      require(!Path.of(relative).isAbsolute && !relative.split("/", -1).exists(s => s == "." || s == ".." || s.isEmpty),
        "Invalid artifact path")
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
    Files.writeString(dir.resolve("artifact.json"), manifest(artifact).render(2))

  private def manifest(artifact: GeneratedArtifact): Obj =
    Obj(
      "backendId" -> artifact.backendId.value,
      "primaryPath" -> artifact.primaryPath,
      "files" -> ujson.Arr.from(artifact.files.map(file => Obj("path" -> file.path)))
    )
