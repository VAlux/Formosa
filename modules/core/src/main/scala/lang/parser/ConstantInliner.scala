package lang.parser

import lang.model.flow.*
import lang.model.flow.Flow.*
import lang.model.flow.FlowExpr.*
import lang.model.test.{TestAssertion, TestStmt}

/** Replaces references to constants with their literals before type resolution, so later stages only see literals.
  * Inputs, outputs and local bindings hide a constant with the same name. An imported constant therefore can't change
  * the meaning of an existing flow.
  */
private[parser] final class ConstantInliner(constants: Map[String, FlowLiteral]):
  private type Bound = Set[String]

  def apply(flow: Flow): Flow =
    if constants.isEmpty then flow
    else
      val bound = flow.inputs.map(_.name).toSet + flow.output.name
      flow.copy(statements = statements(flow.statements, bound)._1, tests = flow.tests.map(test))

  def test(c: CallableTest): CallableTest =
    if constants.isEmpty then c
    else
      var bound: Bound = Set.empty
      c.copy(statements = c.statements.map {
        case TestStmt.Flow(stmt) =>
          val (inlined, next) = statement(stmt, bound)
          bound = next
          TestStmt.Flow(inlined)
        case TestStmt.Expect(TestAssertion.Bool(value), source) =>
          TestStmt.Expect(TestAssertion.Bool(expr(value, bound)), source)
        case TestStmt.Expect(TestAssertion.Compare(left, op, right), source) =>
          TestStmt.Expect(TestAssertion.Compare(expr(left, bound), op, expr(right, bound)), source)
      })

  private def statements(stmts: List[FlowStmt], bound: Bound): (List[FlowStmt], Bound) =
    var scope = bound
    val inlined = stmts.map { stmt =>
      val (result, next) = statement(stmt, scope)
      scope = next
      result
    }
    inlined -> scope

  private def statement(stmt: FlowStmt, bound: Bound): (FlowStmt, Bound) =
    given NodeInfo = stmt.info
    stmt match
      case FlowStmt.Let(FlowBinding(name, value, tpe)) =>
        FlowStmt.Let(FlowBinding(name, expr(value, bound), tpe)) -> (bound + name)
      case FlowStmt.Discard(value)              => FlowStmt.Discard(expr(value, bound)) -> bound
      case FlowStmt.Assign(name, value, source) => FlowStmt.Assign(name, expr(value, bound), source) -> bound
      case FlowStmt.Branch(names, cond, yes, no) =>
        FlowStmt.Branch(names, expr(cond, bound), block(yes, bound), block(no, bound)) -> bound
      case FlowStmt.Repeat(names, cond, body) =>
        FlowStmt.Repeat(names, expr(cond, bound), block(body, bound)) -> bound
      case loop: FlowStmt.For =>
        loop.copy(over = loop.over.map(expr(_, bound)), body = block(loop.body, bound + loop.name)) -> bound

  private def block(value: FlowBlock, bound: Bound): FlowBlock =
    val (stmts, scope) = statements(value.statements, bound)
    FlowBlock(stmts, value.values.map(expr(_, scope)))

  private def expr(value: FlowExpr, bound: Bound): FlowExpr =
    given NodeInfo = value.info
    def in(e: FlowExpr): FlowExpr = expr(e, bound)
    def fields(values: List[(String, FlowExpr)]) = values.map((name, e) => name -> in(e))
    value match
      case Var(name)                           => constants.get(name).filterNot(_ => bound(name)).fold(value)(Literal(_))
      case Literal(_)                          => value
      case Call(id, callee, args)              => Call(id, callee, args.map(in))
      case Field(target, name)                 => Field(in(target), name)
      case StructLiteral(values)               => StructLiteral(fields(values))
      case StructUpdate(base, values, src, st) => StructUpdate(in(base), fields(values), src, st)
      case ArrayLiteral(items, element, src)   => ArrayLiteral(items.map(in), element, src)
      case Method(target, name, args, src, t)  => Method(in(target), name, args.map(in), src, t)
      case Lambda(params, body)                => Lambda(params, expr(body, bound ++ params))
      case Index(target, index, source)        => Index(in(target), in(index), source)
      case Binary(op, left, right, source)     => Binary(op, in(left), in(right), source)
      case Negate(arg, source)                 => Negate(in(arg), source)
      case Format(parts, source, types)        => Format(parts.map(in), source, types)
      case Yield(e)                            => Yield(in(e))
      case Recur(args)                         => Recur(args.map(in))
      case IfThenElse(cond, yes, no)           => IfThenElse(in(cond), in(yes), in(no))
      case Match(target, arms, fallback, unit) =>
        Match(in(target), arms.map(a => MatchArm(a.pattern, in(a.body))(using a.info)), fallback.map(in), unit)
      case Do(region) =>
        val (stmts, scope) = statements(region.statements, bound)
        Do(FlowRegion(stmts, expr(region.result, scope)))
      case Loop(bindings, body) =>
        val (stmts, scope) = statements(body.statements, bound ++ bindings.map(_.name))
        val initial = bindings.map(b => b.copy(initialValue = in(b.initialValue)))
        Loop(initial, LoopBody(stmts, expr(body.result, scope)))
