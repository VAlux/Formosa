package versioning.cas

import lang.{BlockDef, StructDef}
import ujson.{Arr, Obj}

import java.security.MessageDigest

object BlockDigests:

  /** Stable JSON payload representing the public block contract plus dependent struct shapes. */
  def signaturePayload(blockDef: BlockDef, structs: List[StructDef] = Nil): String =
    val structsJson = Arr
      .from(structs.map { s =>
        Obj(
          "name" -> s.name,
          "fields" -> Arr.from(s.fields.map(f => Obj("n" -> f.name, "t" -> f.tpe.render)))
        )
      })
      .render()
    normalizeBlock(blockDef) + structsJson

  /** Computes the digest used for cache invalidation from the parsed block definition and dependent structs. */
  def defDigest(blockDef: BlockDef, structs: List[StructDef] = Nil): String =
    sha256Hex(signaturePayload(blockDef, structs).getBytes("UTF-8"))

  /** Normalizes the parsed block definition into the stable JSON payload used for digesting. */
  def normalizeBlock(block: BlockDef): String =
    Obj(
      "name" -> block.name,
      "inputs" -> Arr.from(block.inputs.map(p => Obj("n" -> p.name, "t" -> p.tpe.render))),
      "output" -> Obj("n" -> block.output.name, "t" -> block.output.tpe.render),
      "desc" -> block.description.trim,
      "examples" -> Arr.from(block.examples.map(e => Obj("args" -> e.args, "exp" -> e.value)))
    ).render()

  private def sha256Hex(bytes: Array[Byte]): String =
    val md = MessageDigest.getInstance("SHA-256")
    md.update(bytes)
    md.digest.map(b => f"$b%02x").mkString
