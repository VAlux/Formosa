package backend.go

import http.CompletionClient
import _root_.lang.backend.{BackendId, BackendStdlib, BlockCompiler, GeneratedArtifact, LanguageBackend, ProgramLinker}
import _root_.lang.compiler.{CrystallizationMiddlewareChain, LLMCompiler, Linker}
import _root_.lang.model.BlockDef
import _root_.lang.model.flow.Flow.StructDef
import prompt.GoGenerationPrompt
import ujson.{Arr, Obj}

object GoBackend extends LanguageBackend:
  override val id: BackendId = GeneratedArtifact.GoBackendId

  override def blockSignaturePayload(blockDef: BlockDef, structs: List[StructDef] = Nil): String =
    val systemPrompt =
      if blockDef.output.tpe == _root_.lang.model.FormosaType.Unit then GoGenerationPrompt.renderSystemForEffect
      else GoGenerationPrompt.renderSystem
    val structsJson = Arr
      .from(structs.map { s =>
        Obj(
          "name" -> s.name,
          "fields" -> Arr.from(s.fields.map(f => Obj("n" -> f.name, "t" -> f.tpe.render)))
        )
      })
    Obj(
      "backend" -> id.value,
      "abi" -> GoStdlibBundle.CurrentAbiVersion,
      "system" -> systemPrompt,
      "user" -> GoGenerationPrompt.renderUser(blockDef, structs),
      "structs" -> structsJson
    ).render()

  override def compiler(client: CompletionClient, middlewares: CrystallizationMiddlewareChain): BlockCompiler =
    LLMCompiler(client, middlewares)

  override def linker: ProgramLinker = Linker()

  override def testRunner: _root_.lang.backend.BackendTestRunner = _root_.lang.compiler.TestRunner

  override def stdlib: BackendStdlib = GoStdlib
