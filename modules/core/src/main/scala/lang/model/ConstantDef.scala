package lang.model

import lang.SourceRef
import lang.model.flow.FlowLiteral

/** A `const Name = literal` declaration. Uses are replaced by the literal, so its type follows each context. */
final case class ConstantDef(name: String, value: FlowLiteral, source: SourceRef):
  def render: String = s"const $name = ${ConstantDef.render(value)}"

object ConstantDef:
  def render(value: FlowLiteral): String = value match
    case FlowLiteral.Int32(n)   => n.toString
    case FlowLiteral.Int64(n)   => n.toString
    case FlowLiteral.Float32(n) => n.toString
    case FlowLiteral.Float64(n) => n.toString
    case FlowLiteral.Bool(b)    => b.toString
    case FlowLiteral.Str(s)     => ujson.write(s)
    case other                  => sys.error(s"Unsupported constant value '$other'")
