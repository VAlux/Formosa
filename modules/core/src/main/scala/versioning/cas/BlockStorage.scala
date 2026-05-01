package versioning.cas

import lang.backend.LanguageBackend
import lang.compiler.CrystallizationBlockReport
import lang.model.flow.Flow.StructDef
import lang.model.{Block, BlockDef, BlockState}

import scala.util.Try

class BlockStorage(private val repository: CasRepository, backend: LanguageBackend):
  def storeBlock(
      block: Block,
      structs: List[StructDef] = Nil,
      report: Option[CrystallizationBlockReport] = None
  ): StoredBlock =
    val metadata = BlockVersionMetadata(
      toolchain = ToolchainMetadata.System,
      llm = report
        .flatMap(_.llm)
        .map(stats =>
          LlmUsageMetadata(
            provider = stats.provider,
            model = stats.model,
            temperature = stats.temperature,
            attempts = stats.attempts,
            usage = stats.usage
          )
        )
    )
    val defHash = BlockDigests.defDigest(block.definition, structs, backend)
    val snapshot = Snapshot(block, metadata, defHash)
    val versionRef = repository.commit(backendId = backend.id.value, blockId = block.definition.name, snapshot = snapshot)
    StoredBlock(block, versionRef)

  def pinned(blockId: String): Option[String] = repository.pinned(backend.id.value, blockId)

  def versions(blockId: String): List[(String, String)] = repository.versions(backend.id.value, blockId)

  /** Returns a cached `Block` if the block's definition and all struct definitions are unchanged since the last
    * crystallization. Avoids re-invoking the LLM when neither the spec, examples, nor dependent structs have changed.
    */
  def tryLoad(blockDef: BlockDef, structs: List[StructDef] = Nil): Option[Block] =
    for
      (ref, storedDefHash) <- repository.pinnedEntry(backend.id.value, blockDef.name)
      if storedDefHash.nonEmpty && storedDefHash == BlockDigests.defDigest(blockDef, structs, backend)
      artifact <- loadArtifact(ref)
    yield Block(blockDef.copy(state = BlockState.Crystallized), artifact)

  def loadArtifact(versionRef: String): Option[lang.backend.GeneratedArtifact] =
    Try(repository.loadArtifact(versionRef)).toOption

  def loadGo(versionRef: String): Option[String] =
    loadArtifact(versionRef).map(_.primaryContent)

  case class StoredBlock(block: Block, versionRef: VersionRef)
