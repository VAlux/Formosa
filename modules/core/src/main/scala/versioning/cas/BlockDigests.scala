package versioning.cas

import lang.{BlockDef, StructDef}
import lang.backend.LanguageBackend
import versioning.Fingerprint.{canonical, digest}
import ujson.Obj

object BlockDigests:
  /** Generation, validation and cache lookup share the same type environment. */
  def signaturePayload(blockDef: BlockDef, structs: List[StructDef] = Nil, backend: LanguageBackend): String =
    val selected = backend.generationStructs(blockDef, structs)
    Obj(
      "backend" -> backend.id.value,
      "block" -> normalizeBlock(blockDef),
      "backendSignature" -> backend.blockSignaturePayload(blockDef, selected),
      "structs" -> canonical(selected)
    ).render()

  def defDigest(blockDef: BlockDef, structs: List[StructDef] = Nil, backend: LanguageBackend): String =
    digest(signaturePayload(blockDef, structs, backend))

  /** Contracts are proof inputs. Neither source positions nor mutable cache state define the implementation. */
  private[cas] def normalizeBlock(block: BlockDef): Obj =
    Obj(
      "name" -> block.name,
      "inputs" -> canonical(block.inputs),
      "output" -> canonical(block.output),
      "promptTemplate" -> block.effectivePromptTemplate.canonical,
      "kind" -> canonical(block.kind),
      "effect" -> block.isEffect,
      "capabilities" -> canonical(block.effectiveEffects),
      "tests" -> canonical(block.tests)
    )
