package lang

import shared.Show

import scala.annotation.tailrec

enum BlockState derives CanEqual:
  case Fluid
  case Crystallized

/** Semantic type understood by the parser, flow IR, linker, and code generators.
  *
  * Arrays are fixed-size and homogeneous. They render as `[element: size]` in source and are lowered to generated C
  * wrapper typedefs so they remain assignable and returnable by value.
  */
enum FormosaType derives CanEqual:
  case Int32
  case Int64
  case Float32
  case Float64
  case String
  case Bytes
  case Bool
  case Unit
  case Named(name: scala.Predef.String)
  case Array(elementType: FormosaType, size: Int)

  def render: scala.Predef.String = this match
    case Int32                    => "int"
    case Int64                    => "long"
    case Float32                  => "float"
    case Float64                  => "double"
    case String                   => "string"
    case Bytes                    => "bytes"
    case Bool                     => "bool"
    case Unit                     => "unit"
    case Named(name)              => name
    case Array(elementType, size) => s"[${elementType.render}: $size]"

  override def toString: scala.Predef.String = render

object FormosaType:
  /** Builtin scalar types that can pass directly through CLI parsing and C signatures without helper typedefs. */
  val scalarTypes: Set[FormosaType] = Set(Int32, Int64, Float32, Float64, String, Bool, Unit)

  /** Returns true when a type tree only references builtin scalars or named types known in the current program. */
  @tailrec
  def isKnownType(tpe: FormosaType, knownNamedTypes: Set[String]): Boolean = tpe match
    case Bytes                    => true
    case Named(name)              => knownNamedTypes.contains(name)
    case Array(elementType, size) => size >= 0 && isKnownType(elementType, knownNamedTypes)
    case scalar                   => scalarTypes.contains(scalar)

  /** Returns true when the type tree or any reachable named struct field uses the builtin `bytes` type. */
  def containsBytes(
      tpe: FormosaType,
      structMap: Map[String, StructDef],
      visited: Set[String] = Set.empty
  ): Boolean = tpe match
    case Bytes                    => true
    case Array(elementType, _)    => containsBytes(elementType, structMap, visited)
    case Named(name) if !visited.contains(name) =>
      structMap.get(name).exists(_.fields.exists(field => containsBytes(field.tpe, structMap, visited + name)))
    case _                        => false

  /** Returns true when any of the provided types references `bytes` directly or through named structs. */
  def containsBytes(types: Iterable[FormosaType], structMap: Map[String, StructDef]): Boolean =
    types.exists(containsBytes(_, structMap))

  /** Collects every array type nested inside a type tree, including the outer array itself. */
  def collectArrayTypes(tpe: FormosaType): Set[FormosaType.Array] = tpe match
    case arr @ Array(elementType, _) => collectArrayTypes(elementType) + arr
    case _                           => Set.empty

  /** Collects distinct array types referenced by a set of ports, struct fields, or inferred temporaries. */
  def collectArrayTypes(types: Iterable[FormosaType]): Set[FormosaType.Array] =
    types.flatMap(collectArrayTypes).toSet

enum InterpPathSegment derives CanEqual:
  case Field(name: String)
  case Index(value: Int)

final case class InterpPath(rootInput: String, segments: List[InterpPathSegment] = Nil) derives CanEqual:
  def render: String =
    segments.foldLeft(rootInput) {
      case (acc, InterpPathSegment.Field(name)) => s"$acc.$name"
      case (acc, InterpPathSegment.Index(value)) => s"$acc[$value]"
    }

  def canonical: String = render

enum PromptPart derives CanEqual:
  case Text(value: String)
  case Interpolation(path: InterpPath)

final case class PromptTemplate(parts: List[PromptPart]) derives CanEqual:
  def canonical: String =
    parts
      .map {
        case PromptPart.Text(value) =>
          "text:" + value
            .replace("\\", "\\\\")
            .replace("|", "\\|")
        case PromptPart.Interpolation(path) => s"interp:${path.canonical}"
      }
      .mkString("|")

object PromptTemplate:
  val empty: PromptTemplate = PromptTemplate(Nil)

  def parse(text: String): PromptTemplate =
    val parts = collection.mutable.ListBuffer.empty[PromptPart]
    val current = new StringBuilder
    var idx = 0

    def flushText(): Unit =
      if current.nonEmpty then
        parts += PromptPart.Text(current.result())
        current.clear()

    while idx < text.length do
      if text.startsWith("\\${", idx) then
        current.append("${")
        idx += 3
      else if text.startsWith("${", idx) then
        flushText()
        val end = text.indexOf('}', idx + 2)
        if end < 0 then sys.error("Unclosed prompt interpolation")
        val body = text.substring(idx + 2, end)
        if body.isBlank then sys.error("Empty prompt interpolation")
        parts += PromptPart.Interpolation(parsePath(body))
        idx = end + 1
      else
        current.append(text.charAt(idx))
        idx += 1

    flushText()
    PromptTemplate(parts.toList)

  private def parsePath(raw: String): InterpPath =
    val text = raw.trim
    if text.isEmpty then sys.error("Empty prompt interpolation")
    if text.exists(_.isWhitespace) then sys.error(s"Whitespace is not allowed inside prompt interpolation '$raw'")

    var idx = 0

    def parseIdent(): String =
      if idx >= text.length || !(text.charAt(idx).isLetter || text.charAt(idx) == '_') then
        sys.error(s"Invalid prompt interpolation path '$raw'")
      val start = idx
      idx += 1
      while idx < text.length && (text.charAt(idx).isLetterOrDigit || text.charAt(idx) == '_') do idx += 1
      text.substring(start, idx)

    val root = parseIdent()
    val segments = collection.mutable.ListBuffer.empty[InterpPathSegment]

    while idx < text.length do
      text.charAt(idx) match
        case '.' =>
          idx += 1
          segments += InterpPathSegment.Field(parseIdent())
        case '[' =>
          idx += 1
          val start = idx
          while idx < text.length && text.charAt(idx).isDigit do idx += 1
          if start == idx || idx >= text.length || text.charAt(idx) != ']' then
            sys.error(s"Invalid prompt interpolation index in '$raw'")
          segments += InterpPathSegment.Index(text.substring(start, idx).toInt)
          idx += 1
        case _ =>
          sys.error(s"Invalid prompt interpolation path '$raw'")

    InterpPath(root, segments.toList)

/** Named, typed input or output slot on a block, builtin, or flow. */
final case class Port(name: String, tpe: FormosaType)

/** Set of effect capability names used by flows, blocks, and builtins.
  *
  * Capability names are intentionally plain strings for now so the language can grow provider families such as
  * `terminal`, `time`, `random`, or finer-grained names like `console.read` without changing the model shape.
  */
type EffectSet = Set[String]

object EffectSet:
  /** Canonical empty effect set for pure callables. */
  val empty: EffectSet = Set.empty

  /** Renders an effect set for parser/debug output. */
  def render(effects: EffectSet): String =
    if effects.isEmpty then "<pure>"
    else effects.toList.sorted.mkString(", ")

/** Source-level declaration of a Formosa block.
  *
  * Blocks are either fluid LLM-generated descriptions or crystallized C implementations. Effect metadata records both
  * developer declarations and compiler inference.
  *
  * @param declaredEffects
  *   effects written with `@effects`; `None` means infer from block kind and body
  * @param inferredEffects
  *   effects inferred by the parser/compiler
  */
final case class BlockDef(
    name: String,
    inputs: List[Port],
    output: Port,
    description: String,
    tests: List[CallableTest],
    promptTemplate: PromptTemplate = PromptTemplate.empty,
    state: BlockState = BlockState.Fluid,
    isEffect: Boolean = false,
    declaredEffects: Option[EffectSet] = None,
    inferredEffects: EffectSet = EffectSet.empty
):
  /** Effective effect contract used by validation and rendering. */
  def effectiveEffects: EffectSet = declaredEffects.getOrElse(inferredEffects)

  def effectivePromptTemplate: PromptTemplate =
    if promptTemplate == PromptTemplate.empty then PromptTemplate.parse(description) else promptTemplate

object BlockDef:
  given Show[BlockDef] with
    extension (block: BlockDef)
      override def show(): String =
        s"""BlockDef(
         |  name=${block.name}, 
         |  inputs=${block.inputs},
         |  output=${block.output},
         |  description=${block.description},
         |  tests=${block.tests},
         |  state=${block.state},
         |  isEffect=${block.isEffect},
         |  declaredEffects=${block.declaredEffects.map(EffectSet.render)},
         |  inferredEffects=${EffectSet.render(block.inferredEffects)}
         |)""".stripMargin

final case class Block(
    definition: BlockDef,
    cSource: String
)

/** Source-level call-site identity. Unlike the current wire IR, multiple calls to the same callee in one flow must be
  * distinguishable.
  */
final case class CallId(value: String) extends AnyVal

/** Literal values that can appear directly in flow expressions. */
enum FlowLiteral derives CanEqual:
  case Int32(value: Int)
  case Int64(value: Long)
  case Float32(value: Float)
  case Float64(value: Double)
  case Str(value: String)
  case Bool(value: Boolean)
  case Unit

/** Source-level expression language for expression-oriented flows.
  *
  * This tree preserves the constructs users wrote: nested calls, field access, indexing, struct/array literals, `do`,
  * `if`, and loop-carried `loop` expressions. It is normalized into [[OrderedValue]] before C generation.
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

  /** Homogeneous array literal whose concrete fixed-size type is inferred from context or element values. */
  final case class ArrayLiteral(items: List[FlowExpr]) extends FlowExpr

  /** Zero-based indexing into a fixed-size array value. */
  final case class Index(target: FlowExpr, index: FlowExpr) extends FlowExpr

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

/** Source-level immutable binding inside a flow or expression region. */
final case class FlowBinding(name: String, expr: FlowExpr)

/** One `case <literal>:` arm in a source-level `match` expression. */
final case class MatchArm(pattern: FlowLiteral, body: FlowExpr)

/** Ordered source-level flow statement.
  *
  * Statements are still expression-oriented: a `Let` binds the value of an expression and `Discard` evaluates an
  * expression for its effects or to ignore an unwanted result.
  */
sealed trait FlowStmt derives CanEqual

object FlowStmt:
  final case class Let(binding: FlowBinding) extends FlowStmt
  final case class Discard(expr: FlowExpr) extends FlowStmt

/** Ordered expression region used by `do`, `if` branches, and loop bodies. */
final case class FlowRegion(statements: List[FlowStmt], result: FlowExpr)

/** Initial value for a loop-carried binding in a source-level `loop` expression. */
final case class LoopBinding(name: String, initialValue: FlowExpr)

/** Source-level loop body whose result expression must validate as `yield`, `recur`, or a conditional over them. */
final case class LoopBody(statements: List[FlowStmt], result: FlowExpr)

/** Assertion operator supported in `expect` statements inside callable tests. */
enum TestCompareOp derives CanEqual:
  case Eq
  case Neq
  case Lt
  case Lte
  case Gt
  case Gte

/** Assertion payload supported by callable tests. */
sealed trait TestAssertion derives CanEqual

object TestAssertion:
  final case class Bool(expr: FlowExpr) extends TestAssertion
  final case class Compare(lhs: FlowExpr, op: TestCompareOp, rhs: FlowExpr) extends TestAssertion

/** Ordered test statement attached to a block or flow.
  *
  * Tests intentionally allow Flow-style setup statements interleaved with top-level expectations.
  */
sealed trait TestStmt derives CanEqual

object TestStmt:
  final case class Flow(stmt: FlowStmt) extends TestStmt
  final case class Expect(assertion: TestAssertion, source: String) extends TestStmt

/** Named test case attached to a pure block or pure flow. */
final case class CallableTest(name: String, statements: List[TestStmt])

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
    inferredEffects: EffectSet = EffectSet.empty
):
  /** Effective effect contract used by validation and developer-facing rendering. */
  def effectiveEffects: EffectSet = declaredEffects.getOrElse(inferredEffects)

object Flow:
  private def renderLiteral(literal: FlowLiteral): String = literal match
    case FlowLiteral.Int32(value)   => value.toString
    case FlowLiteral.Int64(value)   => value.toString
    case FlowLiteral.Float32(value) => value.toString
    case FlowLiteral.Float64(value) => value.toString
    case FlowLiteral.Str(value)     => s""""$value""""
    case FlowLiteral.Bool(value)    => value.toString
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
    case FlowExpr.ArrayLiteral(items) =>
      items.map(renderExpr).mkString("[", ", ", "]")
    case FlowExpr.Index(target, index) =>
      s"${renderExpr(target)}[${renderExpr(index)}]"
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

  private def renderStmt(stmt: FlowStmt, indent: String): String = stmt match
    case FlowStmt.Let(FlowBinding(name, expr)) => s"$indent$name = ${renderExpr(expr)}"
    case FlowStmt.Discard(expr)                => s"${indent}_ = ${renderExpr(expr)}"

  given Show[Flow] with
    extension (flow: Flow)
      override def show(): String =
        val body = flow.statements.map(renderStmt(_, "    ")).mkString("\n")
        s"""FlowSource(
           |  name=${flow.name},
           |  inputs=${flow.inputs},
           |  output=${flow.output},
           |  tests=${flow.tests},
           |  declaredEffects=${flow.declaredEffects.map(EffectSet.render)},
           |  inferredEffects=${EffectSet.render(flow.inferredEffects)},
           |  body=
           |$body
           |)""".stripMargin

/** Atomic value in the normalized ordered IR.
  *
  * Atoms are side-effect-free and can be safely embedded as call arguments, field targets, and struct literal fields.
  */
sealed trait OrderedAtom derives CanEqual

object OrderedAtom:
  final case class Var(name: String) extends OrderedAtom
  final case class Literal(value: FlowLiteral) extends OrderedAtom
  final case class Equal(left: OrderedAtom, right: OrderedAtom) extends OrderedAtom
  final case class Struct(fields: List[(String, OrderedAtom)]) extends OrderedAtom
  final case class Field(target: OrderedAtom, name: String) extends OrderedAtom

  /** Fixed-size array literal after normalization has hoisted every item to an atomic value. */
  final case class Array(items: List[OrderedAtom]) extends OrderedAtom

  /** Zero-based array indexing after normalization has hoisted both target and index to atoms. */
  final case class Index(target: OrderedAtom, index: OrderedAtom) extends OrderedAtom

/** Value form in the ordered IR.
  *
  * Non-atomic computations such as calls, conditionals, and loops remain explicit so codegen can preserve source order,
  * lexical scopes, call-site identity, and loop control semantics.
  */
sealed trait OrderedValue derives CanEqual

object OrderedValue:
  final case class Atom(atom: OrderedAtom) extends OrderedValue
  final case class Call(callId: CallId, callee: String, args: List[OrderedAtom]) extends OrderedValue
  final case class Yield(value: OrderedValue) extends OrderedValue
  final case class Recur(args: List[OrderedAtom]) extends OrderedValue
  final case class Condition(
      cond: OrderedAtom,
      thenBranch: OrderedRegion,
      elseBranch: OrderedRegion,
      requireUnitResult: Boolean = false
  )
      extends OrderedValue
  final case class Loop(bindings: List[OrderedLoopBinding], body: OrderedRegion) extends OrderedValue

/** Named value binding in the ordered IR. */
final case class OrderedBinding(name: String, value: OrderedValue)

/** Loop-carried binding after its initializer has been normalized to an atom. */
final case class OrderedLoopBinding(name: String, initialValue: OrderedAtom)

/** Ordered IR statement preserving source evaluation order. */
sealed trait OrderedStmt derives CanEqual

object OrderedStmt:
  final case class Let(binding: OrderedBinding) extends OrderedStmt
  final case class Discard(value: OrderedValue) extends OrderedStmt

/** Ordered IR region used by expression-producing structured control flow. */
final case class OrderedRegion(statements: List[OrderedStmt], result: OrderedValue)

/** Ordered ANF-style flow IR used as the semantic/codegen boundary.
  *
  * This representation is the primary compiler input for structured C generation. It makes evaluation order explicit,
  * keeps only atoms in nested positions, and retains structured `if`/`loop` regions instead of flattening them into the
  * legacy wire graph.
  */
final case class OrderedFlow(
    name: String,
    inputs: List[Port],
    output: Port,
    statements: List[OrderedStmt]
)

object OrderedFlow:
  /** Returns all block, builtin, and sub-flow callees referenced anywhere in the ordered flow body. */
  def getCalleeNames(flow: OrderedFlow): Set[String] =
    def atomCallees(atom: OrderedAtom): Set[String] = atom match
      case OrderedAtom.Var(_) | OrderedAtom.Literal(_) => Set.empty
      case OrderedAtom.Equal(left, right)              => atomCallees(left) ++ atomCallees(right)
      case OrderedAtom.Struct(fields)                  => fields.flatMap { case (_, value) => atomCallees(value) }.toSet
      case OrderedAtom.Field(target, _)                => atomCallees(target)
      case OrderedAtom.Array(items)                    => items.flatMap(atomCallees).toSet
      case OrderedAtom.Index(target, index)            => atomCallees(target) ++ atomCallees(index)

    @tailrec
    def valueCallees(value: OrderedValue): Set[String] = value match
      case OrderedValue.Atom(atom)            => atomCallees(atom)
      case OrderedValue.Call(_, callee, args) => Set(callee) ++ args.flatMap(atomCallees).toSet
      case OrderedValue.Yield(value)          => valueCallees(value)
      case OrderedValue.Recur(args)           => args.flatMap(atomCallees).toSet
      case OrderedValue.Condition(cond, thenBranch, elseBranch, _) =>
        atomCallees(cond) ++ regionCallees(thenBranch) ++ regionCallees(elseBranch)
      case OrderedValue.Loop(bindings, body) =>
        bindings.flatMap(b => atomCallees(b.initialValue)).toSet ++ regionCallees(body)

    def stmtCallees(stmt: OrderedStmt): Set[String] = stmt match
      case OrderedStmt.Let(OrderedBinding(_, value)) => valueCallees(value)
      case OrderedStmt.Discard(value)                => valueCallees(value)

    def regionCallees(region: OrderedRegion): Set[String] =
      region.statements.flatMap(stmtCallees).toSet ++ valueCallees(region.result)

    flow.statements.flatMap(stmtCallees).toSet

  private def renderLiteral(literal: FlowLiteral): String = literal match
    case FlowLiteral.Int32(value)   => value.toString
    case FlowLiteral.Int64(value)   => value.toString
    case FlowLiteral.Float32(value) => value.toString
    case FlowLiteral.Float64(value) => value.toString
    case FlowLiteral.Str(value)     => s""""$value""""
    case FlowLiteral.Bool(value)    => value.toString
    case FlowLiteral.Unit           => "unit"

  private def renderAtom(atom: OrderedAtom): String = atom match
    case OrderedAtom.Var(name)      => name
    case OrderedAtom.Literal(value) => renderLiteral(value)
    case OrderedAtom.Equal(left, right) =>
      s"${renderAtom(left)} == ${renderAtom(right)}"
    case OrderedAtom.Struct(fields) =>
      fields.map { case (name, value) => s"$name = ${renderAtom(value)}" }.mkString("{ ", ", ", " }")
    case OrderedAtom.Field(target, name) =>
      s"${renderAtom(target)}.$name"
    case OrderedAtom.Array(items) =>
      items.map(renderAtom).mkString("[", ", ", "]")
    case OrderedAtom.Index(target, index) =>
      s"${renderAtom(target)}[${renderAtom(index)}]"

  private def renderValue(value: OrderedValue): String = value match
    case OrderedValue.Atom(atom) => renderAtom(atom)
    case OrderedValue.Call(callId, callee, args) =>
      s"$callee(${args.map(renderAtom).mkString(", ")}) @${callId.value}"
    case OrderedValue.Yield(value) =>
      s"yield ${renderValue(value)}"
    case OrderedValue.Recur(args) =>
      s"recur(${args.map(renderAtom).mkString(", ")})"
    case OrderedValue.Condition(cond, thenBranch, elseBranch, _) =>
      s"if ${renderAtom(cond)} then ${renderRegion(thenBranch)} else ${renderRegion(elseBranch)}"
    case OrderedValue.Loop(bindings, body) =>
      val renderedBindings = bindings.map(b => s"${b.name} = ${renderAtom(b.initialValue)}").mkString(", ")
      s"loop ($renderedBindings):\n${renderRegionBody(body)}"

  private def renderRegion(region: OrderedRegion): String =
    (List("do:") ++ renderRegionLines(region)).mkString("\n")

  private def renderRegionBody(region: OrderedRegion): String =
    renderRegionLines(region).mkString("\n")

  private def renderRegionLines(region: OrderedRegion): List[String] =
    region.statements.map(renderStmt(_, "    ")) ++ List(s"    yield ${renderValue(region.result)}")

  private def renderStmt(stmt: OrderedStmt, indent: String): String = stmt match
    case OrderedStmt.Let(OrderedBinding(name, value)) => s"$indent$name = ${renderValue(value)}"
    case OrderedStmt.Discard(value)                   => s"${indent}_ = ${renderValue(value)}"

  given Show[OrderedFlow] with
    extension (flow: OrderedFlow)
      override def show(): String =
        val body = flow.statements.map(renderStmt(_, "    ")).mkString("\n")
        s"""OrderedFlow(
           |  name=${flow.name},
           |  inputs=${flow.inputs},
           |  output=${flow.output},
           |  body=
           |$body
           |)""".stripMargin

/** Identity of one concrete callee invocation in the compatibility wire IR.
  *
  * The optional [[CallId]] prevents repeated calls to the same block/flow from collapsing into one wire variable.
  */
final case class InvocationRef(callee: String, callId: Option[CallId] = None)

/** Endpoint in the legacy wire compatibility representation. */
sealed trait Endpoint:
  val owner: String
  val port: String

object Endpoint:
  /** External flow input endpoint. */
  final case class In(port: String) extends Endpoint { override val owner = "IN" }

  /** External flow output endpoint. */
  final case class Out(port: String) extends Endpoint { override val owner = "OUT" }

  /** Literal value endpoint used when lowering expression literals to the wire subset. */
  final case class Const(value: FlowLiteral) extends Endpoint {
    override val owner = "CONST"
    override val port = value.toString
  }

  /** Struct literal endpoint used by the compatibility path for straight-line struct construction. */
  final case class Struct(fields: List[(String, Endpoint)]) extends Endpoint {
    override val owner = "STRUCT"
    override val port: String = fields.map(_._1).mkString("{", ",", "}")
  }

  /** Array literal endpoint used by the compatibility path for straight-line array construction. */
  final case class Array(items: List[Endpoint]) extends Endpoint {
    override val owner: String = "ARRAY"
    override val port: String = items.length.toString
  }

  /** Field projection endpoint used by the compatibility path for straight-line struct access. */
  final case class Field(target: Endpoint, name: String) extends Endpoint {
    override val owner = "FIELD"
    override val port: String = name
  }

  /** Zero-based array indexing endpoint used by the compatibility path for straight-line array access. */
  final case class Index(target: Endpoint, index: Endpoint) extends Endpoint {
    override val owner = "INDEX"
    override val port = "[]"
  }

  /** Block or sub-flow port endpoint for one concrete invocation. */
  final case class Block(owner: String, port: String, callId: Option[CallId] = None) extends Endpoint

/** Directed connection in the legacy wire compatibility representation. */
final case class Wire(from: Endpoint, to: Endpoint)

/** Legacy wire compatibility IR used for simple straight-line flows and debug output.
  *
  * Structured C generation now consumes [[OrderedFlow]]. This wire form remains useful as a compatibility artifact for
  * the original DAG subset, deterministic invocation-order tests, and inspection of how simple expression flows flatten
  * to wires.
  */
final case class NormalizedFlow(
    name: String,
    inputs: List[Port], // external flow inputs (IN.*)
    output: Port, // external flow output (OUT.*)
    wires: List[Wire]
)

object NormalizedFlow:
  /** Returns the names of all blocks and sub-flows referenced as callees in the flow's wires. */
  def getCalleeNames(flow: NormalizedFlow): Set[String] =
    flow.wires.flatMap { case Wire(from, to) =>
      endpointInvocations(from).map(_.callee) ++ endpointInvocations(to).map(_.callee)
    }.toSet

  /** Returns invocation identities in first-seen order.
    *
    * Multiple calls to the same callee must remain distinct once the normalized IR carries call-site identity.
    */
  def getInvocations(flow: NormalizedFlow): List[InvocationRef] =
    flow.wires.flatMap { case Wire(from, to) => endpointInvocations(from) ++ endpointInvocations(to) }.distinct

  private def endpointInvocations(endpoint: Endpoint): List[InvocationRef] = endpoint match
    case Endpoint.Block(name, _, callId) => List(InvocationRef(name, callId))
    case Endpoint.Struct(fields)         => fields.flatMap { case (_, value) => endpointInvocations(value) }
    case Endpoint.Field(target, _)       => endpointInvocations(target)
    case Endpoint.Array(items)           => items.flatMap(endpointInvocations)
    case Endpoint.Index(target, index)   => endpointInvocations(target) ++ endpointInvocations(index)
    case _                               => Nil

  private def showEndpoint(endpoint: Endpoint): String = endpoint match
    case Endpoint.In(port)     => s"IN.$port"
    case Endpoint.Out(port)    => s"OUT.$port"
    case Endpoint.Const(value) => s"CONST.$value"
    case Endpoint.Struct(fields) =>
      fields.map { case (name, value) => s"$name = ${showEndpoint(value)}" }.mkString("{ ", ", ", " }")
    case Endpoint.Block(owner, port, _) => s"$owner.$port"
    case Endpoint.Field(target, name)   => s"${showEndpoint(target)}.$name"
    case Endpoint.Array(items)          => items.map(showEndpoint).mkString("[", ", ", "]")
    case Endpoint.Index(target, index)  => s"${showEndpoint(target)}[${showEndpoint(index)}]"

  given Show[NormalizedFlow] with
    extension (flow: NormalizedFlow)
      override def show(): String =
        s"""FlowDef(
           |  name=${flow.name},
           |  inputs=${flow.inputs},
           |  output=${flow.output},
           |  wires=
           |${flow.wires.map(w => s"\t\t${showEndpoint(w.from)} -> ${showEndpoint(w.to)}").mkString("\n")}
           |)""".stripMargin

/** Named field in a Formosa struct declaration. */
final case class FieldDef(name: String, tpe: FormosaType)

/** Source-level struct declaration shared by generated block, flow, and runtime C files. */
final case class StructDef(name: String, fields: List[FieldDef])

/** Runtime-backed callable supplied by a provider instead of generated by the LLM.
  *
  * Builtins let the language expose abstract operations such as time, randomness, or terminal I/O while the linker
  * chooses the concrete provider implementation for the active target.
  *
  * @param provider
  *   provider family inferred from the first segment of each declared effect (e.g. `time` from `time.sleep`); all
  *   effects on a single builtin must share the same family prefix
  * @param declaredEffects
  *   effect capabilities required by this builtin
  */
final case class BuiltinDef(
    name: String,
    inputs: List[Port],
    output: Port,
    description: String,
    provider: String,
    declaredEffects: EffectSet
):
  /** Builtins always use their declared effect contract. */
  def effectiveEffects: EffectSet = declaredEffects

object BuiltinDef:
  given Show[BuiltinDef] with
    extension (builtin: BuiltinDef)
      override def show(): String =
        s"""BuiltinDef(
           |  name=${builtin.name},
           |  inputs=${builtin.inputs},
           |  output=${builtin.output},
           |  provider=${builtin.provider},
           |  effects=${EffectSet.render(builtin.declaredEffects)},
           |  description=${builtin.description}
           |)""".stripMargin

/** Complete parsed and normalized program model.
  *
  * `flows` is the source-facing structured AST and is the default representation for developer-facing inspection.
  * `orderedFlows` is the ANF-like semantic/codegen IR. `normalizedFlows` is the legacy wire compatibility artifact for
  * simple straight-line flows and debugging.
  */
final case class ProgramDef(
    structs: List[StructDef] = Nil,
    blocks: List[BlockDef],
    builtins: List[BuiltinDef] = Nil,
    flows: List[Flow] = Nil,
    orderedFlows: List[OrderedFlow] = Nil,
    normalizedFlows: List[NormalizedFlow] = Nil,
    sources: ProgramSources = ProgramSources.empty
)
