package lang.parser

import lang.*
import lang.model.*
import lang.model.flow.Flow.CallableTest
import lang.model.flow.{FlowLiteral, FlowOperator, LoopSource, NodeInfo}

/** Source-flow expression captured by the body parser before lowering and type checking.
  *
  * Lives between the line-based [[FlowParser]] front-end and the typed [[lang.model.flow.FlowExpr]] AST. The raw form
  * mirrors the surface syntax (no call-site identifiers, no requireUnitResult flag, etc.).
  */
private[lang] sealed trait RawFlowExpr:
  def info: NodeInfo

private[lang] object RawFlowExpr:
  final case class Var(name: String)(using val info: NodeInfo) extends RawFlowExpr
  final case class Literal(value: FlowLiteral)(using val info: NodeInfo) extends RawFlowExpr
  final case class Call(callee: String, args: List[RawFlowExpr])(using val info: NodeInfo) extends RawFlowExpr
  final case class Field(target: RawFlowExpr, name: String)(using val info: NodeInfo) extends RawFlowExpr
  final case class Match(scrutinee: RawFlowExpr, cases: List[RawMatchArm], defaultBranch: Option[RawFlowExpr])(using
      val info: NodeInfo
  ) extends RawFlowExpr
  final case class StructLiteral(fields: List[(String, RawFlowExpr)])(using val info: NodeInfo) extends RawFlowExpr

  /** Copy of a struct value with some fields replaced: `{timer with paused: true}`. */
  final case class StructUpdate(base: RawFlowExpr, fields: List[(String, RawFlowExpr)], at: SourceOffset)(using
      val info: NodeInfo
  ) extends RawFlowExpr

  /** Source array or list literal before contextual type inference. `element` is set for `list<int>[1, 2]`. */
  final case class ArrayLiteral(items: List[RawFlowExpr], element: Option[FormosaType], at: SourceOffset)(using
      val info: NodeInfo
  ) extends RawFlowExpr

  /** List function such as `xs.map(x => x + 1)`. Only its arguments can contain a [[Lambda]]. */
  final case class Method(target: RawFlowExpr, name: String, args: List[RawFlowExpr], at: SourceOffset)(using
      val info: NodeInfo
  ) extends RawFlowExpr
  final case class Lambda(params: List[String], body: RawFlowExpr)(using val info: NodeInfo) extends RawFlowExpr

  /** Source postfix indexing operation before it is lowered into the typed flow AST. */
  final case class Index(target: RawFlowExpr, index: RawFlowExpr, at: SourceOffset)(using val info: NodeInfo)
      extends RawFlowExpr
  final case class Do(region: RawFlowRegion)(using val info: NodeInfo) extends RawFlowExpr
  final case class IfThenElse(cond: RawFlowExpr, thenBranch: RawFlowExpr, elseBranch: RawFlowExpr)(using
      val info: NodeInfo
  ) extends RawFlowExpr
  final case class Binary(op: FlowOperator, left: RawFlowExpr, right: RawFlowExpr, at: SourceOffset)(using
      val info: NodeInfo
  ) extends RawFlowExpr
  final case class Negate(arg: RawFlowExpr, at: SourceOffset)(using val info: NodeInfo) extends RawFlowExpr

  /** Interpolated string. Literal text is a string literal, and every other part is an expression in braces. */
  final case class Format(parts: List[RawFlowExpr], at: SourceOffset)(using val info: NodeInfo) extends RawFlowExpr

  /** Records the source lines of an inline expression for its type errors. */
  final case class Located(expr: RawFlowExpr, lines: SourceLines) extends RawFlowExpr:
    def info: NodeInfo = expr.info

  /** The value of a binding with a written type. It appears only directly in a binding. */
  final case class Ascribed(expr: RawFlowExpr, tpe: FormosaType) extends RawFlowExpr:
    def info: NodeInfo = expr.info
  final case class Yield(expr: RawFlowExpr)(using val info: NodeInfo) extends RawFlowExpr
  final case class Recur(args: List[RawFlowExpr])(using val info: NodeInfo) extends RawFlowExpr
  final case class Loop(bindings: List[(String, RawFlowExpr)], body: RawFlowRegion)(using val info: NodeInfo)
      extends RawFlowExpr

/** Raw form of a flow statement (let-binding or discarded expression) inside a do/loop region. */
private[lang] sealed trait RawFlowStmt:
  def info: NodeInfo

private[lang] object RawFlowStmt:
  final case class Let(result: String, expr: RawFlowExpr)(using val info: NodeInfo) extends RawFlowStmt
  final case class Discard(expr: RawFlowExpr)(using val info: NodeInfo) extends RawFlowStmt
  final case class If(cond: RawFlowExpr, yes: List[RawFlowStmt], no: List[RawFlowStmt])(using val info: NodeInfo)
      extends RawFlowStmt
  final case class For(
      name: String,
      over: LoopSource[RawFlowExpr],
      body: List[RawFlowStmt],
      source: Option[SourceRef]
  )(using val info: NodeInfo)
      extends RawFlowStmt

/** Sequence of [[RawFlowStmt]] terminated by a result expression. Mirrors `do:`/loop-body shapes. */
private[lang] case class RawFlowRegion(statements: List[RawFlowStmt], result: RawFlowExpr)

private[lang] case class RawMatchArm(pattern: FlowLiteral, body: RawFlowExpr)(using val info: NodeInfo)

/** Surface (pre-desugar) form of a flow statement. Captures sugared constructs (`var`, `while`, `for`, reassignment
  * with `:=`) before they are normalized into [[RawFlowStmt]].
  */
private[lang] sealed trait RawFlowSurfaceStmt:
  def info: NodeInfo

private[lang] object RawFlowSurfaceStmt:
  final case class Bind(
      result: String,
      expr: RawFlowExpr,
      isMutableDecl: Boolean = false,
      isReassign: Boolean = false,
      source: Option[SourceRef] = None
  )(using val info: NodeInfo)
      extends RawFlowSurfaceStmt
  final case class If(cond: RawFlowExpr, yes: List[RawFlowSurfaceStmt], no: List[RawFlowSurfaceStmt])(using
      val info: NodeInfo
  ) extends RawFlowSurfaceStmt
  final case class While(cond: RawFlowExpr, body: List[RawFlowSurfaceStmt])(using val info: NodeInfo)
      extends RawFlowSurfaceStmt
  final case class For(
      name: String,
      over: LoopSource[RawFlowExpr],
      body: List[RawFlowSurfaceStmt],
      source: Option[SourceRef]
  )(using val info: NodeInfo)
      extends RawFlowSurfaceStmt

/** Pre-validation asset directive description. `content` is populated by [[lang.ImportResolver]] once the asset file
  * has been read.
  */
private[lang] case class RawAssetDef(
    name: String,
    path: String,
    inputs: List[Port] = Nil,
    templated: Boolean = false,
    content: Option[String] = None
)

/** Pre-validation `@derives` directive description. */
private[lang] case class RawDeriveDef(
    targetType: String,
    format: String,
    encoderName: String,
    decoderName: Option[String]
):
  def generatedNames: List[String] = encoderName :: decoderName.toList

private[lang] case class RawClause(directive: String, text: String, source: SourceRef)

/** A block whose contract is checked once imports are merged, because it can refer to imported constants. */
private[lang] case class RawBlock(
    definition: BlockDef,
    clauses: List[RawClause] = Nil,
    outputLabel: Option[String] = None
):
  def name: String = definition.name

/** Surface-level flow as parsed from .fz source, before desugaring and type validation. */
private[lang] case class RawFlow(
    name: String,
    inputs: List[Port],
    output: Port,
    surfaceStatements: List[RawFlowSurfaceStmt],
    tests: List[CallableTest] = Nil,
    declaredEffects: Option[EffectSet] = None,
    clauses: List[RawClause] = Nil,
    outputLabel: Option[String] = None
)

/** All raw definitions parsed from a single source file. No cross-definition validation has run yet. */
private[lang] case class RawProgramDef(
    structs: List[StructDef],
    blocks: List[RawBlock],
    builtins: List[BuiltinDef],
    rawFlows: List[RawFlow],
    assets: List[RawAssetDef] = Nil,
    derives: List[RawDeriveDef] = Nil,
    sources: ProgramSources = ProgramSources.empty,
    enums: List[FormosaType.Finite] = Nil,
    constants: List[ConstantDef] = Nil
)
