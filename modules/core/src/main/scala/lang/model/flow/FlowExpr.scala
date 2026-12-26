package lang.model.flow

import lang.*
import lang.model.FormosaType
import lang.model.flow.Flow.{CallId, FlowRegion, LoopBinding, LoopBody, MatchArm}

/** Source-level expression language for expression-oriented flows.
  *
  * This tree preserves the constructs users wrote: nested calls, field access, indexing, struct/array literals, `do`,
  * `if`, and loop-carried `loop` expressions. It is normalized into [[OrderedValue]] before Go generation.
  */
sealed trait FlowExpr derives CanEqual

object FlowExpr:
  /** Reference to a flow input or a value bound earlier in the current lexical scope. */
  final case class Var(name: String) extends FlowExpr

  /** Literal scalar, string, boolean, or unit value. */
  final case class Literal(value: FlowLiteral) extends FlowExpr

  /** Call to a block, builtin, or flow, tagged with a source-level call-site identity. */
  final case class Call(callId: CallId, callee: String, args: List[FlowExpr]) extends FlowExpr

  /** Field projection from a struct-typed expression. */
  final case class Field(target: FlowExpr, name: String) extends FlowExpr

  /** Untyped struct literal whose concrete struct type is inferred from context or field shape. */
  final case class StructLiteral(fields: List[(String, FlowExpr)]) extends FlowExpr

  /** Copy of a struct value with some fields replaced. The typing pass checks the fields and sets `struct`. */
  final case class StructUpdate(
      base: FlowExpr,
      fields: List[(String, FlowExpr)],
      source: Option[SourceRef] = None,
      struct: Option[StructDef] = None
  ) extends FlowExpr

  /** Homogeneous array or list literal. The concrete fixed-size type of an array is inferred from context or element
    * values. `element` is set for a list, either by the source form `list<int>[1, 2]` or by the typing pass.
    */
  final case class ArrayLiteral(
      items: List[FlowExpr],
      element: Option[FormosaType] = None,
      source: Option[SourceRef] = None
  ) extends FlowExpr

  /** List function such as `xs.map(x => x + 1)`. The typing pass checks the arguments and sets `result`. */
  final case class Method(
      target: FlowExpr,
      name: String,
      args: List[FlowExpr],
      source: Option[SourceRef] = None,
      result: Option[FormosaType] = None
  ) extends FlowExpr

  /** Function given to a [[Method]]. It isn't a value and can't appear anywhere else. */
  final case class Lambda(params: List[String], body: FlowExpr) extends FlowExpr

  /** Zero-based indexing into an array or list value. */
  final case class Index(target: FlowExpr, index: FlowExpr, source: Option[SourceRef] = None) extends FlowExpr

  /** Arithmetic or comparison on two operands of one type. */
  final case class Binary(op: FlowOperator, left: FlowExpr, right: FlowExpr, source: Option[SourceRef] = None)
      extends FlowExpr

  final case class Negate(arg: FlowExpr, source: Option[SourceRef] = None) extends FlowExpr

  /** Interpolated string `f"{won} won"`. Literal text is a string literal. The typing pass checks the parts and sets
    * `types`, one per part.
    */
  final case class Format(parts: List[FlowExpr], source: Option[SourceRef] = None, types: List[FormosaType] = Nil)
      extends FlowExpr

  /** Produces the final value of a loop expression. Only valid as loop control. */
  final case class Yield(expr: FlowExpr) extends FlowExpr

  /** Continues the enclosing loop with replacement values for all loop-carried bindings. */
  final case class Recur(args: List[FlowExpr]) extends FlowExpr

  /** Value-producing conditional expression. Both branches must type-check to the same value type. */
  final case class IfThenElse(cond: FlowExpr, thenBranch: FlowExpr, elseBranch: FlowExpr) extends FlowExpr

  /** Scalar-literal `match` expression lowered later to structured conditionals. */
  final case class Match(
      scrutinee: FlowExpr,
      cases: List[MatchArm],
      defaultBranch: Option[FlowExpr],
      requireUnitResult: Boolean = false
  ) extends FlowExpr

  /** Ordered expression region that evaluates local statements before returning a result expression. */
  final case class Do(region: FlowRegion) extends FlowExpr

  /** Loop expression with explicit loop-carried bindings and a `yield`/`recur` body result. */
  final case class Loop(bindings: List[LoopBinding], body: LoopBody) extends FlowExpr

  def showArray(items: List[FlowExpr], element: Option[FormosaType], show: FlowExpr => String): String =
    items.map(show).mkString(element.fold("[")(t => s"list<${t.render}>["), ", ", "]")

  def showLambda(params: List[String], body: FlowExpr, show: FlowExpr => String): String =
    params match
      case List(param) => s"$param => ${show(body)}"
      case _           => s"${params.mkString("(", ", ", ")")} => ${show(body)}"

  /** Source form of an interpolated string, given a renderer for the inserted expressions. */
  def showFormat(parts: List[FlowExpr], show: FlowExpr => String): String =
    val escapes = Map(
      '\\' -> "\\\\", '"' -> "\\\"", '\n' -> "\\n", '\r' -> "\\r", '\t' -> "\\t", '{' -> "{{", '}' -> "}}"
    )
    parts.map {
      case Literal(FlowLiteral.Str(text)) => text.flatMap(c => escapes.getOrElse(c, c.toString))
      case part                           => s"{${show(part)}}"
    }.mkString("f\"", "", "\"")
