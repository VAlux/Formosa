package versioning.cas

import lang.backend.LanguageBackend
import lang.compiler.CrystallizationBlockReport
import lang.model.flow.Flow.StructDef
import lang.model.{Block, BlockDef, BlockState}
import lang.verification.{BlockEvidence, BlockImplementation, Inspection}

import scala.util.control.NonFatal

class BlockStorage(private val repository: CasRepository, backend: LanguageBackend):
  def storeBlock(
      block: Block,
      structs: List[StructDef] = Nil,
      report: Option[CrystallizationBlockReport] = None,
      proofContext: Option[ProofContext] = None,
      origin: BlockOrigin = BlockOrigin.Generated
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
    val snapshot = Snapshot(block, metadata, defHash, proof, origin)
    val versionRef = repository.commit(backendId = backend.id.value, blockId = block.definition.name, snapshot = snapshot)
    StoredBlock(block, versionRef)

  def pinned(blockId: String): Option[String] = references(blockId)._1

  def versions(blockId: String): List[(String, String)] = repository.versions(backend.id.value, blockId)

  def references(blockId: String): (Option[String], Option[String]) =
    repository.references(backend.id.value, blockId)

  /** The pin a build of this definition would use, or the latest one if none matches. */
  def references(block: BlockDef, structs: List[StructDef]): (Option[String], Option[String]) =
    repository.references(backend.id.value, block.name, Some(BlockDigests.defDigest(block, structs, backend)))

  def latestSource(blockId: String): Option[String] = repository.latestSource(backend.id.value, blockId)

  def inspectArtifact(block: BlockDef, structs: List[StructDef] = Nil): Inspection[Block] =
    repository.inspectArtifact(backend.id.value, block, BlockDigests.defDigest(block, structs, backend))
      .flatMap(a => Inspection.Matching(Block(block.copy(state = BlockState.Crystallized), a)))

  def tryLoad(blockDef: BlockDef, structs: List[StructDef] = Nil): Option[Block] =
    inspectArtifact(blockDef, structs).toOption

  def tryLoadVerified(block: BlockDef, structs: List[StructDef], context: ProofContext): Option[Block] =
    inspectVerified(block, structs, context).toOption

  /** The current proof format binds the generation harness and implementation to the same artifact. */
  def inspectEvidence(block: BlockDef, structs: List[StructDef], context: ProofContext): BlockEvidence =
    val record = inspectVerified(block, structs, context).flatMap { cached =>
      cached.artifact.implementation match
        case Some(ir) => Inspection.Matching(ir)
        case None     => Inspection.Corrupt("Missing implementation IR")
    }
    val origin = repository.origin(backend.id.value, block.name, BlockDigests.defDigest(block, structs, backend))
    BlockEvidence(record, Some(record.state), origin)

  def inspectVerified(block: BlockDef, structs: List[StructDef], context: ProofContext): Inspection[Block] =
    lazy val hash = BlockDigests.defDigest(block, structs, backend)
    repository.inspectVerifiedEntry(backend.id.value, block, hash).flatMap { (artifact, evidence) =>
      BlockStorage.validate(backend, block, artifact, evidence, ir => context.evidence(ir, hash)).flatMap { ir =>
        Inspection.Matching(Block(block.copy(state = BlockState.Crystallized), artifact.copy(implementation = Some(ir))))
      }
    }

  case class StoredBlock(block: Block, versionRef: VersionRef)

object BlockStorage:
  private[cas] def validate(
      backend: LanguageBackend, block: BlockDef, artifact: lang.backend.GeneratedArtifact,
      evidence: ujson.Value, expectedFor: BlockImplementation => ujson.Obj
  ): Inspection[BlockImplementation] =
    import Inspection.*
    try
      BlockImplementation.parse(block, evidence("ir").str) match
        case Left(_) if block.contract.ensures.isEmpty => Stale("Block no longer has postconditions")
        case Left(_) => Corrupt("Invalid implementation IR")
        case Right(ir) =>
          val expected = expectedFor(ir)
          if evidence.obj.keySet != expected.obj.keySet || evidence("format") != expected("format") ||
              evidence("contract").objOpt.isEmpty || evidence("ir").str != ir.canonical ||
              evidence("postconditions").str != "proven" || evidence("harness").str != "passed" then
            Corrupt("Invalid implementation proof record")
          else if evidence("verifier").str != expected("verifier").str then
            Stale("Verifier configuration changed")
          else if evidence != expected then Stale("Block contract or verification semantics changed")
          else if backend.lower(ir) != artifact then Corrupt("Artifact differs from the lowered implementation")
          else Matching(ir)
    catch
      case _: UnsupportedOperationException => Corrupt(s"Backend ${backend.id} cannot lower verified IR")
      case NonFatal(_) => Corrupt("Could not decode or validate implementation evidence")
