package lang.model.flow

import lang.model.FormosaType
import lang.model.FormosaType.{Bool, Float32, Float64, Int32, Int64, ListOf}

/** Binary operators in flow expressions. Both operands have one type. */
enum FlowOperator(val token: String) derives CanEqual:
  case Mul extends FlowOperator("*")
  case Div extends FlowOperator("/")
  case Mod extends FlowOperator("%")
  case Add extends FlowOperator("+")
  case Sub extends FlowOperator("-")
  case Eq extends FlowOperator("==")
  case Ne extends FlowOperator("!=")
  case Le extends FlowOperator("<=")
  case Ge extends FlowOperator(">=")
  case Lt extends FlowOperator("<")
  case Gt extends FlowOperator(">")

  def arithmetic: Boolean = ordinal <= Sub.ordinal
  private def equality: Boolean = this == Eq || this == Ne

  /** Numbers, and strings by Unicode code point. */
  private def ordering: Boolean = !arithmetic && !equality

  /** Type of the result, or the reason why this operator rejects the operand type. */
  def resultType(operand: FormosaType): Either[String, FormosaType] =
    val integer = operand == Int32 || operand == Int64
    val numeric = integer || operand == Float32 || operand == Float64
    val accepted = this match
      case Add     => numeric || operand == FormosaType.String || operand.isInstanceOf[ListOf]
      case Mod     => integer
      case Eq | Ne => numeric || operand == Bool || operand == FormosaType.String || operand == FormosaType.Html ||
        operand.isInstanceOf[FormosaType.Finite]
      case _       => numeric || ordering && operand == FormosaType.String
    if accepted then Right(if arithmetic then operand else Bool)
    else
      val supported = this match
        case Mod           => "int and long"
        case Add           => "numbers, string and lists"
        case _ if equality => "numbers, bool, string, html and enums"
        case _ if ordering => "numbers and string"
        case _             => "numbers"
      Left(s"Operator '$token' supports $supported, found ${operand.render}")

/** Constant arithmetic and text joining with the same results as generated Go and the verifier. */
object FlowOperator:
  import FlowLiteral.{Float32 as F32, Float64 as F64, Int32 as I32, Int64 as I64, Str}

  /** The literal in the target type. Integers can become any wider number, and decimals can become `float`. */
  def widen(literal: FlowLiteral, target: FormosaType): Option[FlowLiteral] = (literal, target) match
    case (I32(n), Int64)   => Some(I64(n))
    case (I32(n), Float32) => Some(F32(n.toFloat))
    case (I32(n), Float64) => Some(F64(n.toDouble))
    case (I64(n), Float32) => Some(F32(n.toFloat))
    case (I64(n), Float64) => Some(F64(n.toDouble))
    case (F64(n), Float32) => Option.when(!n.toFloat.isInfinite)(F32(n.toFloat))
    case _                 => None

  def negate(literal: FlowLiteral): Option[FlowLiteral] = literal match
    case I32(n) => Some(I32(-n))
    case I64(n) => Some(I64(-n))
    case F32(n) => Some(F32(-n))
    case F64(n) => Some(F64(-n))
    case _      => None

  /** Fold arithmetic on two literals, or join two strings. Go rejects constant expressions that overflow or divide by zero. */
  def fold(op: FlowOperator, left: FlowLiteral, right: FlowLiteral): Option[FlowLiteral] = (left, right) match
    case (I32(a), I32(b)) => integer(op, a, b).map(n => I32(n.toInt))
    case (I64(a), I64(b)) => integer(op, a, b).map(I64(_))
    case (I32(a), I64(b)) => integer(op, a, b).map(I64(_))
    case (I64(a), I32(b)) => integer(op, a, b).map(I64(_))
    case (F32(a), F32(b)) =>
      val result = op match
        case Add => Some(a + b)
        case Sub => Some(a - b)
        case Mul => Some(a * b)
        case Div => Some(if b == 0 then 0f else a / b)
        case _   => None
      result.map(n => if n.isInfinite then outOfRange(op) else F32(n))
    case (F64(a), F64(b)) =>
      val result = op match
        case Add => Some(a + b)
        case Sub => Some(a - b)
        case Mul => Some(a * b)
        case Div => Some(if b == 0 then 0d else a / b)
        case _   => None
      result.map(n => if n.isInfinite then outOfRange(op) else F64(n))
    case (Str(a), Str(b)) if op == Add => Some(Str(a + b))
    case (F64(_), I32(_) | I64(_)) => widen(right, Float64).flatMap(fold(op, left, _))
    case (I32(_) | I64(_), F64(_)) => widen(left, Float64).flatMap(fold(op, _, right))
    case _                         => None

  private def integer(op: FlowOperator, a: Long, b: Long): Option[Long] = op match
    case Add => Some(a + b)
    case Sub => Some(a - b)
    case Mul => Some(a * b)
    case Div => Some(if b == 0 then 0 else a / b)
    case Mod => Some(if b == 0 then 0 else a % b)
    case _   => None

  private def outOfRange(op: FlowOperator): Nothing =
    sys.error(s"The constant result of '${op.token}' is out of range")
