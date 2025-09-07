package cas

import lang.{Block, BlockDef}
import ujson.Obj

import java.nio.file.Paths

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
