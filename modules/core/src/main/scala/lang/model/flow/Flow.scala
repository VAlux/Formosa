package lang.model.flow

import lang.*
import lang.model.*
import lang.model.flow.Flow.CallableTest
import lang.model.test.TestStmt
import shared.Show
import lang.verification.Contract

/** Declaration with type parameters. A case class has them as its last field, so that fingerprints can leave them out
  * where there are none.
  */
trait Generic:
  def params: List[String]

/** Source-flow AST boundary.
  *
  * This is the primary expression-oriented representation parsed from user code. It preserves source order and
  * call-site identity.
  */
final case class Flow(
    name: String,
    inputs: List[Port],
    output: Port,
    statements: List[FlowStmt],
    tests: List[CallableTest] = Nil,
    declaredEffects: Option[EffectSet] = None,
    inferredEffects: EffectSet = EffectSet.empty,
    contract: Contract = Contract(),
    params: List[String] = Nil
) extends Generic:
  /** Whether calls use copies of this flow, because it has type parameters or takes functions. */
  def isTemplate: Boolean = params.nonEmpty || inputs.exists(_.tpe.isInstanceOf[FormosaType.Function])

  /** Effective effect contract used by validation and developer-facing rendering. */
  def effectiveEffects: EffectSet = declaredEffects.getOrElse(inferredEffects)

object Flow:
  /** Name of the declaration that a concrete copy such as `Pair<int, string>` or `count<int>#1` comes from. */
  def declaredName(copy: String): String = copy.takeWhile(c => c != '<' && c != '#')

  /** Letters and digits of a name joined with underscores, as in generated code. */
  def joinedName(name: String): String = name.replace("#", "_f").split("[^A-Za-z0-9_]+").mkString("_")

  /** Whether the name belongs to a concrete copy. */
  def isCopy(name: String): Boolean = declaredName(name) != name

  /** Source-level call-site identity. Unlike the current wire IR, multiple calls to the same callee in one flow must be
    * distinguishable.
    */
  final case class CallId(value: String) extends AnyVal

  /** Source-level immutable binding inside a flow or expression region.
    *
    * @param declared type written in the source, as in `x: int = 1`
    */
  final case class FlowBinding(name: String, expr: FlowExpr, declared: Option[FormosaType] = None)

  /** One `case <literal>:` arm in a source-level `match` expression. */
  final case class MatchArm(pattern: FlowLiteral, body: FlowExpr)(using val info: NodeInfo)

  /** Ordered expression region used by `do`, `if` branches, and loop bodies. */
  final case class FlowRegion(statements: List[FlowStmt], result: FlowExpr)

  /** Initial value for a loop-carried binding in a source-level `loop` expression. */
  final case class LoopBinding(name: String, initialValue: FlowExpr, declared: Option[FormosaType] = None)

  /** Source-level loop body whose result expression must validate as `yield`, `recur`, or a conditional over them. */
  final case class LoopBody(statements: List[FlowStmt], result: FlowExpr)

  /** Named test case attached to a pure flow. */
  final case class CallableTest(name: String, statements: List[TestStmt])

  /** Named value binding in the ordered IR. */
  final case class OrderedBinding(name: String, value: OrderedValue)(using val tpe: FormosaType)

  /** Loop-carried binding after its initializer has been normalized to an atom. */
  final case class OrderedLoopBinding(name: String, initialValue: OrderedAtom)(using val tpe: FormosaType)

  /** Ordered IR region used by expression-producing structured control flow. */
  final case class OrderedRegion(statements: List[OrderedStmt], result: OrderedValue)

  /** Named field in a Formosa struct declaration. */
  final case class FieldDef(name: String, tpe: FormosaType)

  /** Source-level struct declaration shared by generated flow and runtime Go files.
    *
    * @param params
    *   type parameters, which only a declaration as written has
    */
  final case class StructDef(name: String, fields: List[FieldDef], params: List[String] = Nil) extends Generic

  private def renderLiteral(literal: FlowLiteral): String = literal match
    case FlowLiteral.Int32(value)   => value.toString
    case FlowLiteral.Int64(value)   => value.toString
    case FlowLiteral.Float32(value) => value.toString
    case FlowLiteral.Float64(value) => value.toString
    case FlowLiteral.Str(value)     => s""""$value""""
    case FlowLiteral.Bool(value)    => value.toString
    case FlowLiteral.Variant(domain, name) => s"${domain.id}.$name"
    case FlowLiteral.Pattern(name, _, _)      => name
    case FlowLiteral.Unit           => "unit"

  private def renderExpr(expr: FlowExpr): String = expr match
    case FlowExpr.Var(name)      => name
    case FlowExpr.Literal(value) => renderLiteral(value)
    case FlowExpr.Call(callId, callee, args) =>
      val renderedArgs = args.map(renderExpr).mkString(", ")
      s"$callee($renderedArgs) @${callId.value}"
    case FlowExpr.Field(target, name) =>
      s"${renderExpr(target)}.$name"
    case FlowExpr.StructLiteral(fields) =>
      fields.map { case (name, value) => s"$name = ${renderExpr(value)}" }.mkString("{ ", ", ", " }")
    case FlowExpr.StructUpdate(base, fields, _, _) =>
      fields.map { case (name, value) => s"$name = ${renderExpr(value)}" }.mkString(s"{ ${renderExpr(base)} with ", ", ", " }")
    case FlowExpr.ArrayLiteral(items, element, _) => FlowExpr.showArray(items, element, renderExpr)
    case FlowExpr.Method(target, name, args, _, _) =>
      s"${renderExpr(target)}.$name(${args.map(renderExpr).mkString(", ")})"
    case FlowExpr.Lambda(params, body) => FlowExpr.showLambda(params, body, renderExpr)
    case FlowExpr.Index(target, index, _) =>
      s"${renderExpr(target)}[${renderExpr(index)}]"
    case FlowExpr.Binary(op, left, right, _) =>
      s"(${renderExpr(left)} ${op.token} ${renderExpr(right)})"
    case FlowExpr.Negate(arg, _) => s"(-${renderExpr(arg)})"
    case FlowExpr.Format(parts, _, _) => FlowExpr.showFormat(parts, renderExpr)
    case FlowExpr.Yield(expr) =>
      s"yield ${renderExpr(expr)}"
    case FlowExpr.Recur(args) =>
      s"recur(${args.map(renderExpr).mkString(", ")})"
    case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
      s"if ${renderExpr(cond)} then ${renderExpr(thenBranch)} else ${renderExpr(elseBranch)}"
    case FlowExpr.Match(scrutinee, cases, defaultBranch, _) =>
      val renderedCases = cases.map { arm =>
        s"    case ${renderLiteral(arm.pattern)}:\n      ${renderExpr(arm.body)}"
      }
      val renderedDefault = defaultBranch.map(body => s"    default:\n      ${renderExpr(body)}").toList
      (List(s"${renderExpr(scrutinee)} match") ++ renderedCases ++ renderedDefault).mkString("\n")
    case FlowExpr.Do(region) =>
      val statements = region.statements.map(renderStmt(_, "    "))
      (List("do:") ++ statements ++ List(s"    yield ${renderExpr(region.result)}")).mkString("\n")
    case FlowExpr.Loop(bindings, body) =>
      val renderedBindings = bindings.map(b => s"${b.name} = ${renderExpr(b.initialValue)}").mkString(", ")
      val renderedBody = body.statements.map(renderStmt(_, "    ")) :+ s"    ${renderExpr(body.result)}"
      (List(s"loop ($renderedBindings):") ++ renderedBody).mkString("\n")

  private def renderStmt(stmt: FlowStmt, indent: String): String = FlowStmt.render(stmt, indent, renderExpr)

  given Show[Flow] with
    extension (flow: Flow)
      override def show(): String =
        val body = flow.statements.map(renderStmt(_, "    ")).mkString("\n")
        s"""FlowSource(
           |  name=${flow.name},${flow.contract.render}
           |  inputs=${flow.inputs},
           |  output=${flow.output},
           |  tests=${flow.tests},
           |  declaredEffects=${flow.declaredEffects.map(EffectSet.render)},
           |  inferredEffects=${EffectSet.render(flow.inferredEffects)},
           |  body=
           |$body
           |)""".stripMargin
