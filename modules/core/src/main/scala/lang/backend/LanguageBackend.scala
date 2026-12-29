package lang.backend

import lang.Result
import lang.compiler.LinkerContext
import lang.model.StaticAssetDef

trait ProgramLinker:
  def link(context: LinkerContext): Result[ToolResult]

trait BackendTestRunner:
  def run(core: entrypoint.Core)(program: lang.ProgramDef): Result[Unit]

trait LanguageBackend:
  def id: BackendId
  def policyExporter: Option[PolicyExporter] = None
  def linker: ProgramLinker
  def testRunner: BackendTestRunner

  /** Emit a loader that reads a static asset relative to the executable. */
  def assetLoaderArtifact(assetDef: StaticAssetDef): GeneratedArtifact
