package lang.model

import lang.model.flow.Flow.CallableTest
import shared.Show
import lang.verification.Contract

/** Named, typed input or output slot on a block, builtin, or flow. */
final case class Port(name: String, tpe: FormosaType)

/** Discriminates the role of a block.
  *
  * `Function` is the default and covers pure / effect blocks whose LLM output is a backend function implementation.
  * `Asset(contentType, outputPath)` marks a block whose LLM output is verbatim asset content (HTML, CSS, JS, …);
  * the crystallized content is written to disk alongside the linked binary and loaded at runtime by a
  * backend-specific loader function. `StaticAsset(contentType, outputPath, content)` is the LLM-free sibling: its
  * `content` is the literal body authored inline in .fz, and it shares the runtime mechanic (file on
  * disk + loader) with `Asset`. `outputPath` is the directory (relative to the binary) where the asset file is
  * placed; an empty string means the asset sits directly next to the binary.
  */
enum BlockKind derives CanEqual:
  case Function
  case Asset(contentType: AssetContentType, outputPath: String)
  case StaticAsset(contentType: AssetContentType, outputPath: String, content: String)

object BlockKind:
  /** Returns `(contentType, outputPath)` for kinds that resolve to a file alongside the binary (both LLM `Asset` and
    * literal `StaticAsset`). Pipeline sites that only care about runtime placement and loader emission use this
    * accessor instead of pattern-matching on each kind separately.
    */
  def assetTarget(kind: BlockKind): Option[(AssetContentType, String)] = kind match
    case Asset(ct, op)          => Some((ct, op))
    case StaticAsset(ct, op, _) => Some((ct, op))
    case Function               => None

/** Source-level declaration of a Formosa block.
  *
  * Blocks are either fluid LLM-generated descriptions or crystallized Go implementations. Effect metadata records both
  * developer declarations and compiler inference.
  *
  * @param declaredEffects
  *   effects written with `@effects`; `None` means infer from block kind and body
  * @param inferredEffects
  *   effects inferred by the parser/compiler
  */
final case class BlockDef(
    name: String,
    inputs: List[Port],
    output: Port,
    description: String,
    tests: List[CallableTest],
    promptTemplate: PromptTemplate = PromptTemplate.empty,
    state: BlockState = BlockState.Fluid,
    isEffect: Boolean = false,
    declaredEffects: Option[EffectSet] = None,
    inferredEffects: EffectSet = EffectSet.empty,
    kind: BlockKind = BlockKind.Function,
    contract: Contract = Contract()
):
  /** Effective effect contract used by validation and rendering. */
  def effectiveEffects: EffectSet = declaredEffects.getOrElse(inferredEffects)

  def effectivePromptTemplate: PromptTemplate =
    if promptTemplate == PromptTemplate.empty then PromptTemplate.parse(description) else promptTemplate

object BlockDef:
  given Show[BlockDef] with
    extension (block: BlockDef)
      override def show(): String =
        s"""BlockDef(
         |  name=${block.name},${block.contract.render}
         |  inputs=${block.inputs},
         |  output=${block.output},
         |  description=${block.description},
         |  tests=${block.tests},
         |  state=${block.state},
         |  isEffect=${block.isEffect},
         |  kind=${block.kind},
         |  declaredEffects=${block.declaredEffects.map(EffectSet.render)},
         |  inferredEffects=${EffectSet.render(block.inferredEffects)}
         |)""".stripMargin
