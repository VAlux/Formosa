package versioning.cas

import lang.backend.LanguageBackend
import lang.compiler.CrystallizationBlockReport
import lang.model.flow.Flow.StructDef
import lang.model.{Block, BlockDef, BlockState}
import lang.verification.{BlockEvidence, BlockImplementation, Inspection}

import scala.util.Try
import scala.util.control.NonFatal

class BlockStorage(private val repository: CasRepository, backend: LanguageBackend):
  def storeBlock(
      block: Block,
      structs: List[StructDef] = Nil,
      report: Option[CrystallizationBlockReport] = None,
      proofContext: Option[ProofContext] = None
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
    val proof = proofContext.map { context =>
      val ir = block.artifact.implementation.getOrElse(sys.error("Missing verified implementation"))
      require(ir.block == block.definition.copy(state = BlockState.Fluid))
      require(backend.lower(ir) == block.artifact.copy(implementation = None))
      context.evidence(ir, defHash)
    }
    val snapshot = Snapshot(block, metadata, defHash, proof)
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

  def tryLoadVerified(block: BlockDef, structs: List[StructDef], context: ProofContext): Option[Block] =
    inspectVerified(block, structs, context).toOption

  /** The current proof format binds the generation harness and implementation to the same artifact. */
  def inspectEvidence(block: BlockDef, structs: List[StructDef], context: ProofContext): BlockEvidence =
    val record = inspectVerified(block, structs, context).flatMap { cached =>
      cached.artifact.implementation match
        case Some(ir) => Inspection.Matching(ir)
        case None     => Inspection.Corrupt("Missing implementation IR")
    }
    BlockEvidence(record, Some(record.state))

  def inspectVerified(block: BlockDef, structs: List[StructDef], context: ProofContext): Inspection[Block] =
    import Inspection.*
    lazy val hash = BlockDigests.defDigest(block, structs, backend)
    repository.inspectVerifiedEntry(backend.id.value, block.name, hash, Some(block)).flatMap { (artifact, evidence) =>
      try
        BlockImplementation.parse(block, evidence("ir").str) match
          case Left(_) if block.contract.ensures.isEmpty => Stale("Block no longer has postconditions")
          case Left(_) => Corrupt("Invalid implementation IR")
          case Right(ir) =>
            val expected = context.evidence(ir, hash)
            if evidence.obj.keySet != expected.obj.keySet || evidence("contract").objOpt.isEmpty ||
                evidence("dependencies").arrOpt.isEmpty || evidence("semantics").strOpt.isEmpty ||
                evidence("implementationLanguage").strOpt.isEmpty ||
                evidence("ir").str != ir.canonical || evidence("postconditions").str != "proven" ||
                evidence("harness").str != "passed" || evidence("definition").str != hash then
              Corrupt("Invalid implementation proof record")
            else if evidence("verifier").str != expected("verifier").str then
              Stale("Verifier configuration changed")
            else if evidence != expected then Stale("Contract environment or verification semantics changed")
            else if backend.lower(ir) != artifact then Corrupt("Artifact differs from the lowered implementation")
            else Matching(Block(block.copy(state = BlockState.Crystallized), artifact.copy(implementation = Some(ir))))
      catch case NonFatal(_) => Corrupt("Could not decode or validate implementation evidence")
    }

  def loadArtifact(versionRef: String): Option[lang.backend.GeneratedArtifact] =
    Try(repository.loadArtifact(versionRef)).toOption

  def loadGo(versionRef: String): Option[String] =
    loadArtifact(versionRef).map(_.primaryContent)

  case class StoredBlock(block: Block, versionRef: VersionRef)
