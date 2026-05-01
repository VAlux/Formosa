package lang.model.flow

/** Literal values that can appear directly in flow expressions. */
enum FlowLiteral derives CanEqual:
  case Int32(value: Int)
  case Int64(value: Long)
  case Float32(value: Float)
  case Float64(value: Double)
  case Str(value: String)
  case Bool(value: Boolean)
  case Unit
