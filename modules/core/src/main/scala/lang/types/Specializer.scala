package lang.types

import lang.{SourceRef, TypeDependencies}
import lang.model.{FormosaType, Port}
import lang.model.flow.*
import lang.model.flow.Flow.*
import lang.model.flow.FlowExpr.*
import lang.model.test.{TestAssertion, TestStmt}

import versioning.Fingerprint

import scala.collection.mutable

/** Flows that use only concrete types.
  *
  * @param flows
  *   flows that need no copies, followed by the copies of the others
  * @param tests
  *   a flow without a body for each copied flow that has tests
  * @param origins
  *   the original flow of each copy
  */
final case class Specialized(flows: List[Flow], tests: List[Flow], origins: Map[String, String])

/** Makes one copy of a generic flow for each set of types that a program uses. A flow that takes functions also gets one
  * copy for each set of functions. The copy contains their bodies, and the values that they use become inputs. The flows
  * are checked and don't call each other in a cycle, so there is an end to the copies.
  *
  * @param limit
  *   number of copies, and of characters in the name of a type, that stops the build. Both can double with each call
  */
final class Specializer(structs: ConcreteStructs, limit: Int = 10000):
  private final case class Excess(message: String, source: Option[SourceRef]) extends RuntimeException

  private var templates = Map.empty[String, Flow]
  private val origins = mutable.LinkedHashMap.empty[String, String]
  private val waiting = mutable.Queue.empty[() => Flow]

  /** Where the current expression comes from. */
  private var origin = Origin()

  /** Copies with functions by their functions, and how many there are of each flow. */
  private val withFunctions = mutable.Map.empty[(String, List[Any]), String]
  private val counts = mutable.Map.empty[String, Int].withDefaultValue(0)

  /** Every name of a value, flow or struct as in generated code. A new name is none of them, so it hides nothing. */
  private val reserved = mutable.Set.empty[String]
  private var inlined = 0

  private def within[A](place: Origin)(body: => A): A =
    val outer = origin
    origin = place
    try body
    finally origin = outer

  /** A new name that is unique in the current copy. */
  private def fresh(name: String, taken: mutable.Set[String]): String =
    val base = if name == "_" then "unused" else name
    val result = Iterator.from(1).map(i => s"${base}_$i").find(n => !reserved(n) && !taken(n)).get
    taken += result
    result

  private var taken = mutable.Set.empty[String]

  def run(flows: List[Flow]): Either[TypeError, Specialized] =
    templates = flows.filter(_.isTemplate).map(f => f.name -> f).toMap
    reserved ++= (flows.map(_.name) ++ structs.simple.map(_.name)).map(Flow.joinedName)
    flows.foreach { f =>
      reserved += f.output.name ++= f.inputs.map(_.name)
      TypeDependencies.visit((f.statements, f.tests)) {
        case Var(name)                => reserved += name
        case Call(_, name, _)         => reserved += Flow.joinedName(name)
        case Lambda(params, _)        => reserved ++= params
        case FlowBinding(name, _, _)  => reserved += name
        case LoopBinding(name, _, _)  => reserved += name
        case FlowStmt.For(name, _, _, _, _, _) => reserved += name
      }
    }
    try
      val simple = flows.filterNot(_.isTemplate).map(flow)
      val tests = flows.filter(f => f.isTemplate && f.tests.nonEmpty).map { f =>
        Flow(f.name, Nil, Port("_", FormosaType.Unit), Nil, f.tests.map(test))
      }
      val copies = List.newBuilder[Flow]
      while waiting.nonEmpty do copies += waiting.dequeue()()
      Right(Specialized(simple ++ copies.result(), tests, origins.toMap))
    catch
      case Excess(message, source) => Left(TypeError(message, source))

  /** A call to the copy that `call` needs. */
  private def copied(call: Call, original: Flow)(using NodeInfo): FlowExpr =
    val args = original.inputs.zip(call.args)
    val functions = args.collect { case (Port(name, _: FormosaType.Function), value) => name -> functionValue(value) }
    val captured = functions.flatMap(_._2.captured).distinctBy(_._1).map((name, t) => name -> structs.concrete(t))
    val types = call.info.types.map(FormosaType.substitute(_, origin.types))
    if types.exists(tooLong) then
      throw Excess(s"'${original.name}' needs a type whose name has more than $limit characters", call.info.source)
    val name = copy(original, types.map(structs.concrete), functions, captured, call.info.source)
    val rest = args.collect { case (Port(_, t), value) if !t.isInstanceOf[FormosaType.Function] => expr(value) }
    val extra = captured.map((name, t) => Var(name)(using NodeInfo(call.info.source, Some(t))))
    Call(callId(call.callId), name, rest ++ extra)

  /** Whether the name of a type is over the limit. Stops counting there, because the parts can be shared many times. */
  private def tooLong(value: FormosaType): Boolean =
    def left(limit: Int, tpe: FormosaType): Int =
      if limit < 0 then limit
      else
        tpe match
          case FormosaType.Applied(name, args)   => args.foldLeft(limit - name.length)(left)
          case FormosaType.Function(inputs, out) => (out :: inputs).foldLeft(limit)(left)
          case FormosaType.Array(element, _)     => left(limit, element)
          case FormosaType.ListOf(element)       => left(limit, element)
          case FormosaType.Named(name)           => limit - name.length
          case _                                 => limit - 1
    left(limit, value) < 0

  /** The function that an argument stands for. */
  private def functionValue(value: FlowExpr): FunctionValue = value match
    case Var(name)      => origin.functions(name)
    case lambda: Lambda => FunctionValue(lambda, origin)
    case other          => sys.error(s"Internal error: '$other' is not a function")

  /** Name of the copy of `original` with these types and functions. */
  private def copy(
      original: Flow,
      args: List[FormosaType],
      functions: List[(String, FunctionValue)],
      captured: List[(String, FormosaType)],
      source: Option[SourceRef]
  ): String =
    val callee = original.name
    val base = if args.isEmpty then callee else FormosaType.Applied(callee, args).render
    def add(name: String): String =
      if !origins.contains(name) then
        if origins.size >= limit then
          throw Excess(s"'$callee' needs more than $limit copies for different types or functions", source)
        origins(name) = callee
        waiting += { () =>
          taken = mutable.Set.empty
          val inputs = captured.map((outer, t) => outer -> Port(fresh(outer, taken), t))
          val names = inputs.map((outer, port) => outer -> port.name).toMap
          val values = functions.map((input, function) => input -> function.renamed(names)).toMap
          val own = original.inputs.filterNot(_.tpe.isInstanceOf[FormosaType.Function])
          val open = original.copy(name = name, inputs = own, tests = Nil, params = Nil)
          val result = within(Origin(original.params.zip(args).toMap, values))(flow(open))
          result.copy(inputs = result.inputs ++ inputs.map(_._2))
        }
      name
    if functions.isEmpty then add(base)
    else
      // Equal functions differ only in the names of their inputs and of the values around them.
      val positions = captured.zipWithIndex.map { case ((name, _), i) => name -> s"$$$i" }.toMap
      val meaning = captured.map(_._2) ++ functions.map((_, f) => Fingerprint.canonical(body(f.renamed(positions), param)))
      withFunctions.get(base -> meaning) match
        case Some(name) => name
        case None =>
          counts(base) += 1
          val name = add(s"$base#${counts(base)}")
          withFunctions(base -> meaning) = name
          name

  private def param(i: Int): String = s"$$in$i"

  /** The body of a function in the current flow, with new names for its inputs. */
  private def body(function: FunctionValue, names: Int => String): FlowExpr =
    val FunctionValue(Lambda(params, value), place) = function
    val inputs = params.zipWithIndex.collect { case (name, i) if name != "_" => name -> names(i) }
    inlined += 1
    within(place.copy(names = place.names ++ inputs))(expr(value))

  /** Puts the body of a function in the place of a call to it. */
  private def inlineCall(function: FunctionValue, args: List[FlowExpr])(using NodeInfo): FlowExpr =
    val names = function.lambda.params.map(fresh(_, taken))
    val inputs = names.zip(args).map { (name, arg) =>
      val value = expr(arg)
      FlowStmt.Let(FlowBinding(name, value))(using value.info)
    }
    Do(FlowRegion(inputs, body(function, names)))

  /** A function can appear several times in one flow, so its calls need new identities there. */
  private def callId(id: CallId): CallId =
    if origin.names.isEmpty && origin.functions.isEmpty then id else CallId(s"${id.value}~$inlined")

  private def tpe(value: FormosaType): FormosaType = structs.concrete(FormosaType.substitute(value, origin.types))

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
      case Var(name)            => Var(origin.names.getOrElse(name, name))
      case Literal(literal) =>
        // A whole number as a `T` becomes a literal of the actual type.
        Literal(summon[NodeInfo].tpe.flatMap(FlowOperator.widen(literal, _)).getOrElse(literal))
      case Call(_, FunctionCall(name), args) => inlineCall(origin.functions(name), args)
      case call @ Call(id, name, args) =>
        templates.get(name) match
          case Some(original) => copied(call, original)
          case None           => Call(callId(id), name, args.map(expr))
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
      case Lambda(params, body) =>
        Lambda(params, within(origin.copy(names = origin.names -- params))(expr(body)))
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
