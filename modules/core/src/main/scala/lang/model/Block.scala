package lang.model

import lang.backend.{GeneratedArtifact, GeneratedFile}

enum BlockState derives CanEqual:
  case Fluid
  case Crystallized

final case class Block(
    definition: BlockDef,
    artifact: GeneratedArtifact
):
  def source: String = artifact.primaryContent

  /** Compatibility accessor for the current Go backend while call sites migrate to backend-neutral artifacts. */
  def goSource: String = source

object Block:
  def apply(definition: BlockDef, goSource: String): Block =
    Block(definition, GeneratedArtifact.single(GeneratedArtifact.GoBackendId, "block.go", goSource))
