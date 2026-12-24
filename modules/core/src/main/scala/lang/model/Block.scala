package lang.model

import lang.backend.GeneratedArtifact

enum BlockState derives CanEqual:
  case Fluid
  case Crystallized

final case class Block(
    definition: BlockDef,
    artifact: GeneratedArtifact
):
  def source: String = artifact.primaryContent
