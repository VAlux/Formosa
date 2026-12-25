package lang.backend

import http.CompletionClient
import lang.Result
import lang.compiler.{CrystallizationMiddlewareChain, LinkerContext}
import lang.model.BlockDef
import lang.model.flow.Flow.StructDef

import java.nio.file.Path
import scala.concurrent.{ExecutionContext, Future}

trait BlockCompiler:
  def generate(block: BlockDef, structs: List[StructDef] = Nil, buildDir: Option[Path] = None)(using
      ExecutionContext
  ): Future[Result[GeneratedArtifact]]

trait ProgramLinker:
  def link(context: LinkerContext): Result[ToolResult]

trait BackendTestRunner:
  def run(core: entrypoint.Core)(program: lang.ProgramDef): Result[Unit]

trait BackendStdlib:
  def tryLoadBlock(blockDef: BlockDef, structs: List[StructDef] = Nil): Option[lang.model.Block]

  def bundle(
      sourceDir: Path,
      bundledDir: Path,
      blockStorage: versioning.cas.BlockStorage,
      compiler: BlockCompiler,
      buildDir: Option[Path],
      timeoutSeconds: Int
  )(using ExecutionContext): Unit

trait LanguageBackend:
  def id: BackendId
  def policyExporter: Option[PolicyExporter] = None
  def implementer: Option[BlockImplementer] = None
  /** Backends opt in only when generation and validation use the same restricted environment. */
  def generationStructs(block: BlockDef, structs: List[StructDef]): List[StructDef] = structs
  def blockSignaturePayload(blockDef: BlockDef, structs: List[StructDef] = Nil): String
  def compiler(client: CompletionClient, middlewares: CrystallizationMiddlewareChain): BlockCompiler
  def verifiedCompiler(
      client: CompletionClient,
      middlewares: CrystallizationMiddlewareChain,
      verifier: lang.verification.Verifier
  ): BlockCompiler = throw UnsupportedOperationException(s"Backend $id does not support verified generation")

  def lower(ir: lang.verification.BlockImplementation): GeneratedArtifact =
    throw UnsupportedOperationException(s"Backend $id does not support verified generation")

  def linker: ProgramLinker
  def testRunner: BackendTestRunner
  def stdlib: BackendStdlib

  /** Renders the backend source for an asset loader function: a zero-argument callable named after the asset block
    * that, when invoked at runtime, reads the asset content from disk relative to the executable and returns it as
    * a string. Implementations must terminate the process with a fatal error if the file cannot be read.
    *
    * Precondition: `blockDef.kind` is a [[lang.model.BlockKind.Asset]].
    */
  def assetLoaderArtifact(blockDef: BlockDef): GeneratedArtifact
