package backend.go

import _root_.lang.backend.*
import _root_.lang.compiler.Linker
import _root_.lang.model.{AssetPaths, StaticAssetDef, StaticAssetContent}
import _root_.backend.go.FormosaGoTypeMapping.sanitizeName
import _root_.backend.go.source.GoSourceTemplateEngine

object GoBackend extends LanguageBackend:
  override val id: BackendId = GeneratedArtifact.GoBackendId
  override val policyExporter: Option[PolicyExporter] = Some(GoPolicyExporter)
  override def linker: ProgramLinker = Linker()

  override def testRunner: _root_.lang.backend.BackendTestRunner = _root_.lang.compiler.TestRunner

  override def assetLoaderArtifact(assetDef: StaticAssetDef): GeneratedArtifact =
    val StaticAssetContent(contentType, outputPath, _) = assetDef.body
    val relativePath = AssetPaths.relativePath(assetDef.name, contentType, outputPath)
    val source = GoSourceTemplateEngine.renderAssetLoader(assetDef.name, relativePath)
    GeneratedArtifact.single(id, s"${sanitizeName(assetDef.name)}_loader.go", source)
