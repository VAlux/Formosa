package verification.smt

import lang.model.FormosaType
import scala.collection.mutable
import scala.util.Try

/** Accept only a complete get-value response for the requested scalar observations. */
private[smt] object SmtModelDecoder:
  private val pair = """\G\s*\(\s*(o[0-9]+)\s+(true|false|#[xb][0-9a-fA-F]+|\(_\s+bv\d+\s+\d+\))\s*\)""".r
  private val decimal = """\(_\s+bv(\d+)\s+(\d+)\)""".r

  def decode(text: String, expected: List[Observation]): Option[Map[String, String]] = Try {
    require(text.startsWith("(") && text.endsWith(")"))
    val body = text.substring(1, text.length - 1).trim
    val remaining = mutable.Map.from(expected.map(o => o.id -> o))
    var end = 0
    val values = pair
      .findAllMatchIn(body)
      .map { entry =>
        end = entry.end
        val obs = remaining.remove(entry.group(1)).get
        val raw = entry.group(2)
        val decoded = obs.tpe match
          case FormosaType.Bool =>
            require(raw == "true" || raw == "false")
            raw
          case tpe =>
            val bits = SmtEncoder.width(tpe)
            val unsigned = raw match
              case decimal(n, width) if width.toInt == bits => BigInt(n)
              case s"#x$hex" if hex.length * 4 == bits      => BigInt(hex, 16)
              case s"#b$binary" if binary.length == bits    => BigInt(binary, 2)
              case _                                        => throw IllegalArgumentException("Expected a bitvector")
            require(unsigned.bitLength <= bits)
            tpe match
              case domain: FormosaType.Finite =>
                require(unsigned < domain.variants.size)
                s"${domain.id}.${domain.variants(unsigned.toInt)}"
              case _ =>
                val signed = if unsigned.testBit(bits - 1) then unsigned - (BigInt(1) << bits) else unsigned
                signed.toString
        obs.name -> decoded
      }
      .toMap
    require(remaining.isEmpty && end == body.length)
    values
  }.toOption
