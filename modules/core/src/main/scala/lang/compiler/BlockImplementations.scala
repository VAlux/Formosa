package lang.compiler

import lang.*
import lang.backend.*
import lang.backend.ImplementationStage.*
import lang.model.{AssetPaths, Block, BlockKind, BlockState}
import lang.verification.{BlockImplementation, ConfiguredVerifier, EvidenceState, ProgramVerifier}
import versioning.cas.{BlockOrigin, BlockStorage, ProofContext}

/** Stores code written by the caller in the same slots that crystallization fills. */
final class BlockImplementations(program: ProgramDef, backend: LanguageBackend, storage: BlockStorage):
  import BlockImplementations.*

  private val structs = program.structs

  private def invalid(message: String, source: Option[SourceRef] = None) =
    Result.failure(DiagnosticDomain.compiling, message, source)

  private def implementer: Result[BlockImplementer] = backend.implementer match
    case Some(value) => Right(value)
    case None        => invalid(s"Backend '${backend.id}' does not accept supplied implementations")

  private def bundled(block: BlockDef): Boolean = backend.stdlib.tryLoadBlock(block, structs).nonEmpty

  private def isStatic(block: BlockDef): Boolean = block.kind match
    case BlockKind.StaticAsset(_, _, _) => true
    case _                              => false

  /** Blocks reachable from Main, or every block in a library, that a build could not link. */
  def pending: Result[List[Pending]] =
    val selected =
      if program.orderedFlows.exists(_.name.equalsIgnoreCase("Main")) then
        ProgramTrace.from(program).map(trace => program.blocks.filter(b => trace.blocks.contains(b.name)))
      else Right(program.blocks)
    for
      backendImplementer <- implementer
      blocks <- selected
    yield blocks.filterNot(b => isStatic(b) || bundled(b)).flatMap { block =>
      val state = storage.inspectArtifact(block, structs).state
      Option.when(state != EvidenceState.Matching) {
        val request = block.kind match
          case BlockKind.Function => Some(backendImplementer.describe(block, backend.generationStructs(block, structs)))
          case _                  => None
        Pending(
          block,
          state,
          PromptInterpolation.renderBlockDescription(block, structs),
          request,
          BlockImplementation.validateSignature(block).isRight,
          storage.latestSource(block.name)
        )
      }
    }

  /** Reject a bad request as a whole. After that each block succeeds or fails alone. */
  def store(sources: List[(String, String)], verifier: Option[ConfiguredVerifier]): Result[List[Outcome]] =
    val names = sources.map(_._1)
    val duplicates = names.diff(names.distinct).distinct
    val selected = Result.sequence(names.distinct.map { name =>
      program.blocks.find(_.name == name) match
        case None => invalid(s"Unknown block '$name'")
        case Some(block) =>
          val source = program.sources.blocks.get(name)
          if isStatic(block) then invalid(s"'$name' is a static asset. Edit its body instead", source)
          else if bundled(block) then invalid(s"'$name' already ships with Formosa", source)
          else Right(name -> block)
    })
    for
      _ <- if duplicates.isEmpty then Right(())
        else invalid(s"More than one file for ${duplicates.map(n => s"'$n'").mkString(", ")}")
      backendImplementer <- implementer
      blocks <- selected
    yield
      val byName = blocks.toMap
      sources.map { (name, text) =>
        val block = byName(name)
        val result = check(backendImplementer, block, text, verifier).left.map(_.at(program.sources.blocks.get(name)))
        Outcome(block, result.map { artifact =>
          val stored = storage.storeBlock(
            Block(block.copy(state = BlockState.Crystallized), artifact),
            structs,
            proofContext = verifier.map(new ProofContext(_)),
            origin = BlockOrigin.Supplied
          )
          Stored(stored.versionRef.digest, verifier.nonEmpty)
        })
      }

  private def check(
      backendImplementer: BlockImplementer, block: BlockDef, text: String, verifier: Option[ConfiguredVerifier]
  ): Either[ImplementationFailure, GeneratedArtifact] =
    val types = backend.generationStructs(block, structs)
    def validated(artifact: GeneratedArtifact) = backendImplementer.validate(block, types, artifact).map(_ => artifact)
    verifier match
      case Some(engine) =>
        for
          ir <- BlockImplementation.parse(block, text).left.map(ImplementationFailure(Source, _))
          _ <- ProgramVerifier.verifyBlock(ir, engine).left.map { failure =>
            ImplementationFailure(Proof, failure.report, counterexample = failure.counterexample)
          }
          artifact <- validated(backend.lower(ir).copy(implementation = Some(ir)))
        yield artifact
      case None =>
        block.kind match
          case BlockKind.Asset(contentType, directory) =>
            if text.isBlank then
              Left(ImplementationFailure(Source, DiagnosticReport.one(
                Diagnostic(DiagnosticDomain.compiling, s"The file for '${block.name}' is empty"))))
            else
              Right(GeneratedArtifact.single(backend.id, AssetPaths.relativePath(block.name, contentType, directory), text))
          case _ => backendImplementer.read(block, types, text).flatMap(validated)

object BlockImplementations:
  final case class Pending(
      block: BlockDef,
      state: EvidenceState,
      description: String,
      request: Option[ImplementationRequest],
      canVerify: Boolean,
      previous: Option[String]
  )

  final case class Stored(ref: String, proven: Boolean)

  final case class Outcome(block: BlockDef, result: Either[ImplementationFailure, Stored]):
    def warnings: List[String] =
      Option.when(result.isRight && block.kind == BlockKind.Function && block.tests.isEmpty)(
        "No tests are declared, so the code was only compiled"
      ).toList
