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
  def blockSignaturePayload(blockDef: BlockDef, structs: List[StructDef] = Nil): String
  def compiler(client: CompletionClient, middlewares: CrystallizationMiddlewareChain): BlockCompiler
  def linker: ProgramLinker
  def testRunner: BackendTestRunner
  def stdlib: BackendStdlib
