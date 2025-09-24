package versioning.cas

import lang.Block
import ujson.Obj

import scala.util.Try

class BlockStorage(private val repository: CasRepository):
  case class StoredBlock(block: Block, versionRef: VersionRef)
  private def createGeneralMetadata(): Obj =
    // TODO: replace with actual values, inferred from the current contex
    ujson.Obj(
      "toolchain" -> ujson.Obj("wabt" -> "1.0.36", "graalvm" -> "24.2.2", "wasi" -> false),
      "model" -> ujson.Obj("name" -> "gpt-4o-mini", "temperature" -> 0.2)
    )

  def storeBlock(block: Block): StoredBlock =
    val snapshot = Snapshot(block, createGeneralMetadata())
    val versionRef = repository.commit(blockId = block.definition.name, snapshot = snapshot)
    StoredBlock(block, versionRef)

  def pinned(blockId: String): Option[String] = repository.pinned(blockId)

  def versions(blockId: String): List[(String, String)] = repository.versions(blockId)

  def loadWasm(versionRef: String): Option[Array[Byte]] =
    Try(repository.loadWasm(versionRef)).toOption
