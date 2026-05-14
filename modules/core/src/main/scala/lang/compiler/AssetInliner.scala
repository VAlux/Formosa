package lang.compiler

import lang.backend.GeneratedArtifact
import lang.model.{AssetReferences, BlockDef, BlockKind}

import java.util.regex.Matcher

/** Expands `${name()}` references in `BlockKind.StaticAsset` content against sibling asset blocks.
  *
  * Resolution rules:
  *
  *   - The referenced name must resolve to another asset block in the program — either a literal `StaticAsset`
  *     (whose own content is recursively expanded first) or an LLM `Asset` (whose crystallized artifact content is
  *     pasted in verbatim).
  *   - References to non-asset blocks, to unknown names, or to themselves (cycles) are link-time errors.
  *   - LLM-crystallized content is treated as opaque: `${...}` markers inside an LLM `Asset` are NOT expanded. Only
  *     `StaticAsset` bodies are scanned for references. This preserves the contract that LLM output is verbatim.
  *
  * Placeholder grammar: `${\s*<ident>\s*\(\s*\)\s*}`. Tokens without `()` (e.g. `${color}`) are left as literal text
  * in the output — only zero-arg call-style markers are recognized. There is no escape sequence in v1.
  */
object AssetInliner:
  private val referencePattern = AssetReferences.pattern

  /** Returns a copy of `blockArtifacts` where each asset block's primary content has had `${name()}` references
    * resolved. Non-asset entries pass through unchanged. Throws a `RuntimeException` with a descriptive message on
    * unknown references, non-asset targets, or cycles — the linker's existing `catch` converts that into a linking
    * diagnostic.
    */
  def expand(
      blockDefs: Map[String, BlockDef],
      blockArtifacts: Map[String, GeneratedArtifact]
  ): Map[String, GeneratedArtifact] =
    val cache = scala.collection.mutable.Map.empty[String, String]

    def resolveContent(name: String, path: List[String]): String =
      cache.get(name) match
        case Some(value) => value
        case None =>
          if path.contains(name) then
            sys.error(
              s"StaticAsset reference cycle detected: ${(path :+ name).mkString(" -> ")}"
            )
          val blockDef = blockDefs.getOrElse(
            name,
            sys.error(s"StaticAsset reference '$${$name()}' targets unknown block '$name'")
          )
          val expanded = blockDef.kind match
            case BlockKind.StaticAsset(_, _, content) =>
              referencePattern.replaceAllIn(
                content,
                matched =>
                  val referenced = matched.group(1)
                  Matcher.quoteReplacement(resolveContent(referenced, path :+ name))
              )
            case BlockKind.Asset(_, _) =>
              blockArtifacts
                .get(name)
                .map(_.primaryContent)
                .getOrElse(
                  sys.error(
                    s"StaticAsset reference '$${$name()}' targets asset block '$name' that has no crystallized artifact"
                  )
                )
            case BlockKind.Function =>
              sys.error(
                s"StaticAsset reference '$${$name()}' targets non-asset block '$name'; only StaticAsset and Asset blocks can be inlined"
              )
          cache(name) = expanded
          expanded

    blockArtifacts.map { case (name, artifact) =>
      val isAssetBlock = blockDefs.get(name).flatMap(b => BlockKind.assetTarget(b.kind)).isDefined
      if !isAssetBlock then name -> artifact
      else
        val expanded = resolveContent(name, Nil)
        val updatedFiles = artifact.files.map { file =>
          if file.path == artifact.primaryPath then file.copy(content = expanded) else file
        }
        name -> artifact.copy(files = updatedFiles)
    }
