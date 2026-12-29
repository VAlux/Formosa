package lang.backend

import lang.Result
import lang.compiler.LinkerContext

trait ProgramLinker:
  def link(context: LinkerContext): Result[ToolResult]

trait BackendTestRunner:
  def run(core: entrypoint.Core)(program: lang.ProgramDef): Result[Unit]

trait LanguageBackend:
  def id: BackendId
  def policyExporter: Option[PolicyExporter] = None
  def linker: ProgramLinker
  def testRunner: BackendTestRunner
