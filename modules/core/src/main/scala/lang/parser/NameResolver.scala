package lang.parser

import lang.SourceRef
import lang.model.FormosaType
import lang.model.flow.*
import lang.model.flow.Flow.*
import lang.model.flow.FlowExpr.*
import lang.model.test.{TestAssertion, TestStmt}
import lang.types.TypeChecker

/** Gives every reference in a flow or test the full name of its declaration, and replaces constants with their
  * literals. Later stages see only literals and names such as `strings.length`.
  *
  * Inputs, outputs and local bindings hide a constant or module with the same name. An imported constant therefore
  * can't change the meaning of an existing flow.
  *
  * @param constants
  *   values by full name
  * @param report
  *   receives names that exist but can't be used here. The type checker reports names that don't exist
  */
private[parser] final class NameResolver(
    scope: NameScope,
    constants: Map[String, FlowLiteral],
    report: (String, Option[SourceRef]) => Unit
):
  private type Bound = Set[String]

  private var owner = ""
  private var calls = 0

  private def full(kind: NameKind, written: String, source: Option[SourceRef]): String =
    val ResolvedName(name, problem) = scope.resolve(kind, written)
    problem.foreach(report(_, source))
    name

  def tpe(value: FormosaType, source: Option[SourceRef]): FormosaType = value match
    case FormosaType.Named(name)          => FormosaType.Named(full(NameKind.Type, name, source))
    case FormosaType.Array(element, size) => FormosaType.Array(tpe(element, source), size)
    case FormosaType.ListOf(element)      => FormosaType.ListOf(tpe(element, source))
    case other                            => other

  def flow(value: Flow): Flow =
    owner = value.name
    val bound = value.inputs.map(_.name).toSet + value.output.name
    value.copy(statements = statements(value.statements, bound)._1, tests = value.tests.map(test(value.name, _)))

  def test(callable: String, c: CallableTest): CallableTest =
    owner = s"$callable::${c.name}"
    var bound: Bound = Set.empty
    c.copy(statements = c.statements.map {
      case TestStmt.Flow(stmt) =>
        val (resolved, next) = statement(stmt, bound)
        bound = next
        TestStmt.Flow(resolved)
      case TestStmt.Expect(TestAssertion.Bool(value), source) =>
        TestStmt.Expect(TestAssertion.Bool(expr(value, bound)), source)
      case TestStmt.Expect(TestAssertion.Compare(left, op, right), source) =>
        TestStmt.Expect(TestAssertion.Compare(expr(left, bound), op, expr(right, bound)), source)
    })

  private def statements(stmts: List[FlowStmt], bound: Bound): (List[FlowStmt], Bound) =
    var current = bound
    val resolved = stmts.map { stmt =>
      val (result, next) = statement(stmt, current)
      current = next
      result
    }
    resolved -> current

  private def statement(stmt: FlowStmt, bound: Bound): (FlowStmt, Bound) =
    given NodeInfo = stmt.info
    stmt match
      case FlowStmt.Let(FlowBinding(name, value, declared)) =>
        val written = declared.map(tpe(_, stmt.info.source))
        FlowStmt.Let(FlowBinding(name, expr(value, bound), written)) -> (bound + name)
      case FlowStmt.Discard(value)              => FlowStmt.Discard(expr(value, bound)) -> bound
      case FlowStmt.Assign(name, value, source) => FlowStmt.Assign(name, expr(value, bound), source) -> bound
      case FlowStmt.Branch(names, cond, yes, no) =>
        FlowStmt.Branch(names, expr(cond, bound), block(yes, bound), block(no, bound)) -> bound
      case FlowStmt.Repeat(names, cond, body) =>
        FlowStmt.Repeat(names, expr(cond, bound), block(body, bound)) -> bound
      case loop: FlowStmt.For =>
        loop.copy(over = loop.over.map(expr(_, bound)), body = block(loop.body, bound + loop.name)) -> bound

  private def block(value: FlowBlock, bound: Bound): FlowBlock =
    val (stmts, inner) = statements(value.statements, bound)
    FlowBlock(stmts, value.values.map(expr(_, inner)))

  /** A constant, or an enum in front of a variant. */
  private def named(written: String, value: FlowExpr): FlowExpr =
    given NodeInfo = value.info
    val source = value.info.source
    val constant = scope.resolve(NameKind.Constant, written)
    constants.get(constant.full) match
      case Some(literal) =>
        constant.problem.foreach(report(_, source))
        Literal(literal)
      case None => Var(full(NameKind.Type, written, source))

  private def expr(value: FlowExpr, bound: Bound): FlowExpr =
    given NodeInfo = value.info
    val source = value.info.source
    def in(e: FlowExpr): FlowExpr = expr(e, bound)
    def fields(values: List[(String, FlowExpr)]) = values.map((name, e) => name -> in(e))
    def module(name: String): Boolean = !bound(name) && scope.isModule(name)
    value match
      case Var(name)            => if bound(name) then value else named(name, value)
      case Literal(_)           => value
      case Call(id, name, args) =>
        // Only a statement such as `terminal.write(text)` already has a prefix here.
        ModuleNames.moduleOf(name).filter(bound) match
          case Some(local) =>
            val function = name.drop(local.length + 1)
            if TypeChecker.listFunctions.contains(function) then
              report(s"'$local' is a local value here, so the result of '$name' is not used", source)
            Method(Var(local), function, args.map(in), source)
          case None => Call(id, full(NameKind.Callable, name, source), args.map(in))
      case Field(Var(prefix), name) if module(prefix) => named(s"$prefix.$name", value)
      case Field(target, name)                        => Field(in(target), name)
      case Method(Var(prefix), name, args, _, _) if module(prefix) =>
        calls += 1
        val callee = full(NameKind.Callable, s"$prefix.$name", source)
        Call(CallId(s"$owner#m$calls:$callee"), callee, args.map(in))
      case Method(target, name, args, src, t)  => Method(in(target), name, args.map(in), src, t)
      case StructLiteral(values)               => StructLiteral(fields(values))
      case StructUpdate(base, values, src, st) => StructUpdate(in(base), fields(values), src, st)
      case ArrayLiteral(items, element, src)   => ArrayLiteral(items.map(in), element.map(tpe(_, source)), src)
      case Lambda(params, body)                => Lambda(params, expr(body, bound ++ params))
      case Index(target, index, src)           => Index(in(target), in(index), src)
      case Binary(op, left, right, src)        => Binary(op, in(left), in(right), src)
      case Negate(arg, src)                    => Negate(in(arg), src)
      case Format(parts, src, types)           => Format(parts.map(in), src, types)
      case Yield(e)                            => Yield(in(e))
      case Recur(args)                         => Recur(args.map(in))
      case IfThenElse(cond, yes, no)           => IfThenElse(in(cond), in(yes), in(no))
      case Match(target, arms, fallback, unit) =>
        Match(in(target), arms.map(a => MatchArm(a.pattern, in(a.body))(using a.info)), fallback.map(in), unit)
      case Do(region) =>
        val (stmts, inner) = statements(region.statements, bound)
        Do(FlowRegion(stmts, expr(region.result, inner)))
      case Loop(bindings, body) =>
        val (stmts, inner) = statements(body.statements, bound ++ bindings.map(_.name))
        // A start value can use the bindings before it.
        var visible = bound
        val initial = bindings.map { b =>
          val start = b.initialValue
          val resolved =
            b.copy(initialValue = expr(start, visible), declared = b.declared.map(tpe(_, start.info.source)))
          visible += b.name
          resolved
        }
        Loop(initial, LoopBody(stmts, expr(body.result, inner)))
