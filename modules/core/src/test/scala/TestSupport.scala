package testsupport

import lang.{DiagnosticRenderer, DiagnosticReport, Result}
import lang.backend.*
import lang.compiler.CrystallizationMiddlewareChain
import lang.model.BlockDef
import lang.model.flow.Flow.StructDef
import http.CompletionClient

object TestSupport:
  object DummyBackend extends StubBackend

  class StubBackend extends LanguageBackend:
    override val id: BackendId = BackendId("dummy")
    override def blockSignaturePayload(blockDef: BlockDef, structs: List[StructDef] = Nil): String =
      structs.map(_.name).mkString(",")
    override def compiler(client: CompletionClient, middlewares: CrystallizationMiddlewareChain): BlockCompiler =
      throw UnsupportedOperationException("DummyBackend compiler is not available")
    override def linker: ProgramLinker =
      throw UnsupportedOperationException("DummyBackend linker is not available")
    override def testRunner: BackendTestRunner =
      throw UnsupportedOperationException("DummyBackend test runner is not available")
    override def stdlib: BackendStdlib =
      throw UnsupportedOperationException("DummyBackend stdlib is not available")
    override def assetLoaderArtifact(blockDef: BlockDef): GeneratedArtifact =
      throw UnsupportedOperationException("DummyBackend asset loader is not available")

  def unwrap[A](result: Result[A]): A =
    result match
      case Right(value) => value
      case Left(report) =>
        throw RuntimeException(render(report))

  def expectFailure[A](result: Result[A]): DiagnosticReport =
    result match
      case Left(report) => report
      case Right(_)     => throw RuntimeException("Expected failure result")

  def render(report: DiagnosticReport): String =
    DiagnosticRenderer.render(report)
