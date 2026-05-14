package lang.compiler

import lang.PromptInterpolation
import lang.model.flow.Flow.StructDef
import lang.model.{AssetContentType, BlockDef}
import shared.Resources

/** Backend-agnostic prompt builders for crystallizing LLM-generated asset blocks.
  *
  * The system prompt is loaded from a content-type-specific resource (`prompts/asset_<kind>.md`) bundled with the core
  * module. The user prompt embeds the block's interpolated description and the declared content type. Backends do not
  * need to specialize these prompts: asset generation describes HTML/CSS/JS at the source-language level, not at the
  * backend-language level.
  */
object AssetPrompts:
  def renderSystem(contentType: AssetContentType): String =
    Resources
      .load(s"prompts/${contentType.promptResourceName}")
      .getOrElse(sys.error(s"Missing asset prompt resource for content type '${contentType.mime}'"))

  def renderUser(block: BlockDef, contentType: AssetContentType, structs: List[StructDef] = Nil): String =
    val renderedDescription = PromptInterpolation.renderBlockDescription(block, structs)
    s"""|Asset specification:
        |- Name: ${block.name}
        |- Content-Type: ${contentType.mime}
        |- Description: $renderedDescription
        |
        |Produce the asset content.
        |OUTPUT: only the ${contentType.mime} content, nothing else.
        |""".stripMargin
