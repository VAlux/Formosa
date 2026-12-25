package backend.go

import _root_.lang.backend.*
import _root_.lang.compiler.{AssetPrompts, CrystallizationMiddlewareChain, LLMCompiler, Linker}
import _root_.lang.model.flow.Flow.StructDef
import _root_.lang.model.{AssetPaths, BlockDef, BlockKind, FormosaType}
import _root_.backend.go.FormosaGoTypeMapping.sanitizeName
import _root_.backend.go.source.GoSourceTemplateEngine
import http.CompletionClient
import prompt.GoGenerationPrompt
import ujson.Obj

object GoBackend extends LanguageBackend:
  override val id: BackendId = GeneratedArtifact.GoBackendId
  override val policyExporter: Option[PolicyExporter] = Some(GoPolicyExporter)
  override val implementer: Option[BlockImplementer] = Some(GoBlockImplementer)

  override def generationStructs(block: BlockDef, structs: List[StructDef]): List[StructDef] =
    _root_.lang.TypeDependencies.forBlock(block, structs)

  override def blockSignaturePayload(blockDef: BlockDef, structs: List[StructDef] = Nil): String =
    val (systemPrompt, userPrompt) = blockDef.kind match
      case BlockKind.Asset(contentType, _) =>
        AssetPrompts.renderSystem(contentType) -> AssetPrompts.renderUser(blockDef, contentType, structs)
      case _ =>
        val system = if blockDef.output.tpe == FormosaType.Unit then GoGenerationPrompt.renderSystemForEffect
          else GoGenerationPrompt.renderSystem
        system -> GoGenerationPrompt.renderUser(blockDef, structs)
    Obj("abi" -> GoStdlibBundle.CurrentAbiVersion, "system" -> systemPrompt, "user" -> userPrompt).render()

  override def compiler(client: CompletionClient, middlewares: CrystallizationMiddlewareChain): BlockCompiler =
    LLMCompiler(client, middlewares)

  override def verifiedCompiler(
      client: CompletionClient,
      middlewares: CrystallizationMiddlewareChain,
      verifier: _root_.lang.verification.Verifier
  ): BlockCompiler = LLMCompiler(client, middlewares, Some(verifier))

  override def lower(ir: _root_.lang.verification.BlockImplementation): GeneratedArtifact =
    VerifiedGoLowering.lower(ir)

  override def linker: ProgramLinker = Linker()

  override def testRunner: _root_.lang.backend.BackendTestRunner = _root_.lang.compiler.TestRunner

  override def stdlib: BackendStdlib = GoStdlib

  override def assetLoaderArtifact(blockDef: BlockDef): GeneratedArtifact =
    val (contentType, outputPath) = BlockKind.assetTarget(blockDef.kind).getOrElse(
      sys.error(s"assetLoaderArtifact requires an asset block kind, got ${blockDef.kind} for block '${blockDef.name}'")
    )
    val relativePath = AssetPaths.relativePath(blockDef.name, contentType, outputPath)
    val source = GoSourceTemplateEngine.renderAssetLoader(blockDef.name, relativePath)
    GeneratedArtifact.single(id, s"${sanitizeName(blockDef.name)}_loader.go", source)
