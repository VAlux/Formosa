package lang.parser

import lang.SourceRef
import lang.model.{FormosaType, Port}
import lang.model.flow.*
import lang.model.flow.Flow.*
import lang.model.flow.FlowExpr.*
import lang.model.test.{TestAssertion, TestStmt}
import lang.types.{FunctionCall, TypeChecker}

/** Gives every reference in a flow or test the full name of its declaration, and replaces constants with their
  * literals. Later stages see only literals and names such as `strings.length`.
  *
  * Inputs, outputs and local bindings hide a constant or module with the same name. An imported constant therefore
  * can't change the meaning of an existing flow.
  *
  * @param constants
  *   values by full name
  * @param typeParams
  *   type parameters of a declared struct or enum by full name, or `None` for an unknown type
  * @param report
  *   receives names that exist but can't be used here. The type checker reports names that don't exist
  */
private[parser] final class NameResolver(
    scope: NameScope,
    constants: Map[String, FlowLiteral],
    typeParams: String => Option[List[String]],
    report: (String, Option[SourceRef]) => Unit
):
  private type Bound = Set[String]

  private var owner = ""
  private var typeNames = List.empty[String]
  private var functions = Set.empty[String]
  private var calls = 0

  private def full(kind: NameKind, written: String, source: Option[SourceRef]): String =
    val ResolvedName(name, problem) = scope.resolve(kind, written)
    problem.foreach(report(_, source))
    name

  /** The type of a flow input. Only this can be a function, and its own inputs and result can't. */
  def input(value: FormosaType, source: Option[SourceRef], params: List[String]): FormosaType = value match
    case FormosaType.Function(in, out) =>
      if in.contains(FormosaType.Unit) then report("A function can't take unit", source)
      FormosaType.Function(in.map(tpe(_, source, params)), tpe(out, source, params))
    case other => tpe(other, source, params)

  /** Gives a written type its full names, and reports a struct without the right number of types.
    *
    * @param params
    *   type parameters of the declaration that contains the type
    */
  def tpe(value: FormosaType, source: Option[SourceRef], params: List[String] = typeNames): FormosaType =
    def in(inner: FormosaType) = tpe(inner, source, params)
    def count(n: Int) = if n == 1 then "1 type" else s"$n types"
    value match
      case FormosaType.Named(name) if params.contains(name) => FormosaType.Param(name)
      case FormosaType.Applied(name, _) if params.contains(name) =>
        report(s"'$name' is a type parameter, so it takes no types", source)
        FormosaType.Param(name)
      case FormosaType.Named(name) =>
        val resolved = full(NameKind.Type, name, source)
        typeParams(resolved).filter(_.nonEmpty).foreach { needed =>
          report(s"'$name' needs ${count(needed.size)}, such as $name${needed.mkString("<", ", ", ">")}", source)
        }
        FormosaType.Named(resolved)
      case FormosaType.Applied(name, args) =>
        val resolved = full(NameKind.Type, name, source)
        typeParams(resolved).filter(_.size != args.size).foreach { needed =>
          val problem =
            if needed.isEmpty then "has no type parameters" else s"needs ${count(needed.size)}, found ${args.size}"
          report(s"'$name' $problem", source)
        }
        if args.contains(FormosaType.Unit) then report("A type argument can't be unit", source)
        FormosaType.Applied(resolved, args.map(in))
      case _: FormosaType.Function =>
        report("Only a flow input can be a function", source)
        FormosaType.misplacedFunction
      case FormosaType.Array(element, size) => FormosaType.Array(in(element), size)
      case FormosaType.ListOf(element)      => FormosaType.ListOf(in(element))
      case other                            => other

  def flow(value: Flow): Flow =
    owner = value.name
    typeNames = value.params
    functions = value.inputs.collect { case Port(name, _: FormosaType.Function) => name }.toSet
    val bound = value.inputs.map(_.name).toSet + value.output.name
    val body = statements(value.statements, bound)._1
    // A test picks its own types.
    typeNames = Nil
    functions = Set.empty
    value.copy(statements = body, tests = value.tests.map(test(value.name, _)))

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
    /** An argument can also be the name of a flow or builtin. */
    def argument(e: FlowExpr): FlowExpr =
      def function(written: String, declared: Boolean): FlowExpr =
        if !declared || constants.contains(scope.resolve(NameKind.Constant, written).full) then in(e)
        else Var(full(NameKind.Callable, written, e.info.source))(using e.info)
      e match
        case Var(name) if !bound(name) => function(name, scope.declares(NameKind.Callable, name))
        case Field(Var(prefix), name) if module(prefix) =>
          function(s"$prefix.$name", scope.modules.get(prefix).exists(_.names.of(NameKind.Callable)(name)))
        case _ => in(e)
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
          case None if functions(name) => Call(id, FunctionCall(name), args.map(argument))
          case None                    => Call(id, full(NameKind.Callable, name, source), args.map(argument))
      case Field(Var(prefix), name) if module(prefix) => named(s"$prefix.$name", value)
      case Field(target, name)                        => Field(in(target), name)
      case Method(Var(prefix), name, args, _, _) if module(prefix) =>
        calls += 1
        val callee = full(NameKind.Callable, s"$prefix.$name", source)
        Call(CallId(s"$owner#m$calls:$callee"), callee, args.map(argument))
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
