package lang.types

import lang.SourceRef
import lang.model.{FormosaType, Port}
import lang.model.flow.*
import lang.model.flow.Flow.*
import lang.model.flow.FlowExpr.*
import lang.model.test.{TestAssertion, TestStmt}

import scala.collection.mutable

/** Flows that use only concrete types.
  *
  * @param flows
  *   flows without type parameters, followed by the copies of generic ones
  * @param tests
  *   a flow without a body for each generic flow that has tests
  * @param origins
  *   the generic flow of each copy
  */
final case class Specialized(flows: List[Flow], tests: List[Flow], origins: Map[String, String])

/** Makes one copy of a generic flow for each set of types that a program uses. The flows are checked and don't call each
  * other in a cycle, so there is an end to the copies.
  *
  * @param limit
  *   number of copies that stops the build, because the number can double with each call
  */
final class Specializer(structs: ConcreteStructs, limit: Int = 10000):
  private final case class Excess(callee: String, source: Option[SourceRef]) extends RuntimeException

  private var generic = Map.empty[String, Flow]
  private val origins = mutable.LinkedHashMap.empty[String, String]
  private val waiting = mutable.Queue.empty[() => Flow]

  /** Types of the parameters in the flow that is being copied. */
  private var types = Map.empty[String, FormosaType]

  def run(flows: List[Flow]): Either[TypeError, Specialized] =
    generic = flows.filter(_.params.nonEmpty).map(f => f.name -> f).toMap
    try
      val simple = flows.filter(_.params.isEmpty).map(flow)
      val tests = flows.filter(f => f.params.nonEmpty && f.tests.nonEmpty).map { f =>
        Flow(f.name, Nil, Port("_", FormosaType.Unit), Nil, f.tests.map(test))
      }
      val copies = List.newBuilder[Flow]
      while waiting.nonEmpty do copies += waiting.dequeue()()
      Right(Specialized(simple ++ copies.result(), tests, origins.toMap))
    catch
      case Excess(callee, source) =>
        Left(TypeError(s"'$callee' needs more than $limit copies for different types", source))

  /** Name of the copy that a call needs. */
  private def copy(callee: String, args: List[FormosaType], source: Option[SourceRef]): String =
    val name = FormosaType.Applied(callee, args).render
    if !origins.contains(name) then
      if origins.size >= limit then throw Excess(callee, source)
      origins(name) = callee
      val original = generic(callee)
      waiting += { () =>
        types = original.params.zip(args).toMap
        flow(original.copy(name = name, tests = Nil, params = Nil))
      }
    name

  private def tpe(value: FormosaType): FormosaType = structs.concrete(FormosaType.substitute(value, types))

  private def info(value: NodeInfo): NodeInfo = value.copy(tpe = value.tpe.map(tpe), types = Nil)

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
      case Literal(literal) =>
        // A whole number as a `T` becomes a literal of the actual type.
        Literal(summon[NodeInfo].tpe.flatMap(FlowOperator.widen(literal, _)).getOrElse(literal))
      case Call(id, name, args) =>
        val callee = if value.info.types.isEmpty then name else copy(name, value.info.types.map(tpe), value.info.source)
        Call(id, callee, args.map(expr))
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
