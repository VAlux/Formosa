package lang.model

import lang.model.flow.Flow.CallableTest
import shared.Show

/** Named, typed input or output slot on a block, builtin, or flow. */
final case class Port(name: String, tpe: FormosaType)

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
    inferredEffects: EffectSet = EffectSet.empty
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
         |  name=${block.name}, 
         |  inputs=${block.inputs},
         |  output=${block.output},
         |  description=${block.description},
         |  tests=${block.tests},
         |  state=${block.state},
         |  isEffect=${block.isEffect},
         |  declaredEffects=${block.declaredEffects.map(EffectSet.render)},
         |  inferredEffects=${EffectSet.render(block.inferredEffects)}
         |)""".stripMargin
