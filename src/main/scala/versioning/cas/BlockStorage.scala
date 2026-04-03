package versioning.cas

import lang.{Block, BlockDef, BlockState}
import ujson.Obj

import scala.util.Try

class BlockStorage(private val repository: CasRepository):
  case class StoredBlock(block: Block, versionRef: VersionRef)

  def storeBlock(block: Block): StoredBlock =
    val metadata = Obj(
      "toolchain" -> Obj("clang" -> "system"),
      "model"     -> Obj("temperature" -> 0.2)
    )
    val snapshot   = Snapshot(block, metadata)
    val versionRef = repository.commit(blockId = block.definition.name, snapshot = snapshot)
    StoredBlock(block, versionRef)

  def pinned(blockId: String): Option[String] = repository.pinned(blockId)

  def versions(blockId: String): List[(String, String)] = repository.versions(blockId)

  def loadC(versionRef: String): Option[String] =
    Try(repository.loadC(versionRef)).toOption

  /** Returns a cached [[Block]] if the block's definition is unchanged since the last crystallization.
    * Avoids re-invoking the LLM when neither the spec nor examples have changed.
    */
  def tryLoad(blockDef: BlockDef): Option[Block] =
    for
      (ref, storedDefHash) <- repository.pinnedEntry(blockDef.name)
      if storedDefHash.nonEmpty && storedDefHash == repository.defDigest(blockDef)
      cSource              <- loadC(ref)
    yield Block(blockDef.copy(state = BlockState.Crystallized), cSource)
