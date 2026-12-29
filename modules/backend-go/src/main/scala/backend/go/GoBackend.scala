package backend.go

import _root_.lang.backend.*
import _root_.lang.compiler.Linker

object GoBackend extends LanguageBackend:
  override val id: BackendId = GeneratedArtifact.GoBackendId
  override val policyExporter: Option[PolicyExporter] = Some(GoPolicyExporter)
  override def linker: ProgramLinker = Linker()

  override def testRunner: _root_.lang.backend.BackendTestRunner = _root_.lang.compiler.TestRunner
