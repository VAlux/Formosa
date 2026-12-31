package lang.types

import lang.model.FormosaType
import lang.model.flow.*
import lang.model.flow.Flow.*
import lang.model.flow.FlowExpr.*
import lang.model.test.{TestAssertion, TestStmt}

/** Turns checked flows into flows that use only concrete types. */
final class Specializer(structs: ConcreteStructs):
  def run(flows: List[Flow]): List[Flow] = flows.map(flow)

  private def tpe(value: FormosaType): FormosaType = structs.concrete(value)

  private def info(value: NodeInfo): NodeInfo = value.copy(tpe = value.tpe.map(tpe))

  private def flow(value: Flow): Flow =
    value.copy(
      inputs = value.inputs.map(p => p.copy(tpe = tpe(p.tpe))),
      output = value.output.copy(tpe = tpe(value.output.tpe)),
      statements = value.statements.map(statement),
      tests = value.tests.map(test)
    )

  private def test(value: CallableTest): CallableTest =
    value.copy(statements = value.statements.map {
      case TestStmt.Flow(stmt)                               => TestStmt.Flow(statement(stmt))
      case TestStmt.Expect(TestAssertion.Bool(value), text) => TestStmt.Expect(TestAssertion.Bool(expr(value)), text)
      case TestStmt.Expect(TestAssertion.Compare(left, op, right), text) =>
        TestStmt.Expect(TestAssertion.Compare(expr(left), op, expr(right)), text)
    })

  private def statement(stmt: FlowStmt): FlowStmt =
    given NodeInfo = info(stmt.info)
    stmt match
      case FlowStmt.Let(FlowBinding(name, value, declared)) =>
        FlowStmt.Let(FlowBinding(name, expr(value), declared.map(tpe)))
      case FlowStmt.Discard(value)               => FlowStmt.Discard(expr(value))
      case FlowStmt.Assign(name, value, source)  => FlowStmt.Assign(name, expr(value), source)
      case FlowStmt.Branch(names, cond, yes, no) => FlowStmt.Branch(names, expr(cond), block(yes), block(no))
      case FlowStmt.Repeat(names, cond, body)    => FlowStmt.Repeat(names, expr(cond), block(body))
      case FlowStmt.For(name, over, names, body, source, item) =>
        FlowStmt.For(name, over.map(expr), names, block(body), source, item.map(tpe))

  private def block(value: FlowBlock): FlowBlock = FlowBlock(value.statements.map(statement), value.values.map(expr))

  private def expr(value: FlowExpr): FlowExpr =
    given NodeInfo = info(value.info)
    def fields(values: List[(String, FlowExpr)]) = values.map((name, e) => name -> expr(e))
    value match
      case Var(name)            => Var(name)
      case Literal(literal)     => Literal(literal)
      case Call(id, name, args) => Call(id, name, args.map(expr))
      case Field(target, name)  => Field(expr(target), name)
      case Method(target, name, args, source, result) =>
        Method(expr(target), name, args.map(expr), source, result.map(tpe))
      case StructLiteral(values) => StructLiteral(fields(values))
      case StructUpdate(base, values, source, struct) =>
        val target = expr(base)
        val definition = struct.map { s =>
          (structs.simple ++ structs.copies).find(d => target.info.tpe.contains(FormosaType.Named(d.name))).getOrElse(s)
        }
        StructUpdate(target, fields(values), source, definition)
      case ArrayLiteral(items, element, source) => ArrayLiteral(items.map(expr), element.map(tpe), source)
      case Lambda(params, body)                 => Lambda(params, expr(body))
      case Index(target, index, source)         => Index(expr(target), expr(index), source)
      case Binary(op, left, right, source)      => Binary(op, expr(left), expr(right), source)
      case Negate(arg, source)                  => Negate(expr(arg), source)
      case Format(parts, source, types)         => Format(parts.map(expr), source, types.map(tpe))
      case Yield(e)                             => Yield(expr(e))
      case Recur(args)                          => Recur(args.map(expr))
      case IfThenElse(cond, yes, no)            => IfThenElse(expr(cond), expr(yes), expr(no))
      case Match(target, arms, fallback, unit) =>
        val cases = arms.map(a => MatchArm(a.pattern, expr(a.body))(using info(a.info)))
        Match(expr(target), cases, fallback.map(expr), unit)
      case Do(region) => Do(FlowRegion(region.statements.map(statement), expr(region.result)))
      case Loop(bindings, body) =>
        val start = bindings.map(b => LoopBinding(b.name, expr(b.initialValue), b.declared.map(tpe)))
        Loop(start, LoopBody(body.statements.map(statement), expr(body.result)))
