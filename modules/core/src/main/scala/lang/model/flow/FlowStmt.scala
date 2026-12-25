package lang.model.flow

import lang.SourceRef
import lang.model.flow.Flow.FlowBinding

/** Ordered source-level flow statement. */
sealed trait FlowStmt derives CanEqual

/** Statements in their own scope, followed by the new values of the variables that the enclosing statement updates. */
final case class FlowBlock(statements: List[FlowStmt], values: List[FlowExpr])

object FlowStmt:
  final case class Let(binding: FlowBinding) extends FlowStmt

  /** Evaluates an expression for its effects or to ignore an unwanted result. */
  final case class Discard(expr: FlowExpr) extends FlowStmt

  /** Update of a variable declared with `var`. The variable keeps its type. */
  final case class Assign(name: String, expr: FlowExpr, source: Option[SourceRef] = None) extends FlowStmt

  /** Statement `if`. Afterwards `names` hold the values from the branch that ran. */
  final case class Branch(names: List[String], cond: FlowExpr, yes: FlowBlock, no: FlowBlock) extends FlowStmt

  /** Statement `while`. Each iteration replaces `names` with the values of `body`. */
  final case class Repeat(names: List[String], cond: FlowExpr, body: FlowBlock) extends FlowStmt

  /** Expressions evaluated directly by `stmt` and by the statements nested in it, in source order. */
  def expressions(stmt: FlowStmt): List[FlowExpr] =
    def block(b: FlowBlock): List[FlowExpr] = b.statements.flatMap(expressions) ++ b.values
    stmt match
      case Let(FlowBinding(_, expr))   => List(expr)
      case Discard(expr)               => List(expr)
      case Assign(_, expr, _)          => List(expr)
      case Branch(_, cond, yes, no)    => cond :: (block(yes) ++ block(no))
      case Repeat(_, cond, body)       => cond :: block(body)

  def render(stmt: FlowStmt, indent: String, expr: FlowExpr => String): String =
    def block(b: FlowBlock): String = b.statements.map(s => "\n" + render(s, indent + "  ", expr)).mkString
    stmt match
      case Let(FlowBinding(name, value)) => s"$indent$name = ${expr(value)}"
      case Discard(value)                => s"${indent}_ = ${expr(value)}"
      case Assign(name, value, _)        => s"$indent$name := ${expr(value)}"
      case Branch(_, cond, yes, no) =>
        val other = if no.statements.isEmpty then "" else s"\n${indent}else:${block(no)}"
        s"${indent}if ${expr(cond)}:${block(yes)}$other"
      case Repeat(_, cond, body) => s"${indent}while ${expr(cond)}:${block(body)}"
