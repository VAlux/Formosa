package lang.compiler

import http.{ChatMessage, CompletionClient}
import lang.backend.{BackendId, GeneratedArtifact}
import lang.model.flow.Flow.StructDef
import lang.model.{AssetContentType, BlockDef, BlockKind, AssetPaths}
import logging.Logger

/** Backend-agnostic crystallization for asset blocks.
  *
  * Invokes the LLM with content-type-specific prompts, strips any model-emitted code fences, and returns a
  * [[GeneratedArtifact]] whose single file path is the asset's relative on-disk path (`<outputPath>/<name>.<ext>`).
  * The artifact carries raw asset bytes; backends are expected to place this file alongside the linked binary and
  * emit their own loader function via [[lang.backend.LanguageBackend.assetLoaderArtifact]].
  */
object AssetCompiler:
  private val temperature: Double = 0.2

  def generate(
      block: BlockDef,
      backendId: BackendId,
      client: CompletionClient,
      middlewares: CrystallizationMiddlewareChain,
      structs: List[StructDef] = Nil
  ): GeneratedArtifact =
    val (contentType, outputPath) = block.kind match
      case BlockKind.Asset(ct, op) => (ct, op)
      case other =>
        sys.error(s"AssetCompiler.generate requires a BlockKind.Asset, got $other for block '${block.name}'")
    val systemPrompt = AssetPrompts.renderSystem(contentType)
    val userPrompt = AssetPrompts.renderUser(block, contentType, structs)
    val messages = Seq(ChatMessage("system", systemPrompt), ChatMessage("user", userPrompt))
    Logger.debug("llm", s"sending asset request for '${block.name}' (${contentType.mime})")
    val completion = client.complete(messages, temperature = temperature)
    middlewares.onLlmCallCompleted(block, 1, completion, temperature)
    val content = stripFences(completion.content)
    Logger.debug("llm", s"received ${content.linesIterator.length} content lines for asset '${block.name}'")
    GeneratedArtifact.single(backendId, AssetPaths.relativePath(block.name, contentType, outputPath), content)

  private def stripFences(raw: String): String =
    raw
      .replaceAll("(?s)```[a-zA-Z0-9_+\\-]*\\s*", "")
      .replaceAll("(?s)```\\s*", "")
      .replaceAll("(?s)<think>.*?</think>", "")
      .trim
