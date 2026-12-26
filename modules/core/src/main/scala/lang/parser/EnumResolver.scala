package lang.parser

import lang.model.{FormosaType, Port}
import lang.model.FormosaType.*
import lang.model.flow.*
import lang.model.flow.Flow.*
import lang.model.flow.FlowExpr.*
import lang.model.test.{TestAssertion, TestCompareOp, TestStmt}

private[parser] final case class FlowTypeError(message: String, source: Option[lang.SourceRef])
    extends RuntimeException(message)

/** Resolve contextual variant names before normalization, including in test expressions. Check operator operands and
  * settle the types of integer literals and flow outputs. Other scalar mismatches are reported during code generation.
  */
private[parser] final class EnumResolver(
    domains: Map[String, Finite],
    structs: Map[String, StructDef],
    signatures: Map[String, (List[Port], Port)],
    widenLiterals: Boolean = true
):

  private type Env = Map[String, FormosaType]
  private type Typed = (FlowExpr, Option[FormosaType])

  private def check(actual: Option[FormosaType], expected: Option[FormosaType]): Unit =
    if (actual ++ expected).exists(_.isInstanceOf[Finite]) && actual != expected then
      sys.error(s"Expected ${expected.fold("a known type")(_.render)}, found ${actual.fold("unknown")(_.render)}")

  private def variant(domain: Finite, name: String): FlowLiteral.Variant =
    if !domain.variants.contains(name) then sys.error(s"Unknown variant '${domain.id}.$name'")
    FlowLiteral.Variant(domain, name)

  private def numeric(tpe: FormosaType): Boolean = tpe == Int32 || tpe == Int64 || tpe == Float32 || tpe == Float64

  private def widens(from: FormosaType, to: FormosaType): Boolean =
    (from == Int32 && numeric(to) && to != Int32) || (from == Int64 && (to == Float32 || to == Float64)) ||
      (from == Float64 && to == Float32)

  /** Whether a numeric expression consists of literals, so its type can follow its context. */
  private def flexible(value: FlowExpr): Boolean = value match
    case Literal(_: (FlowLiteral.Int32 | FlowLiteral.Int64 | FlowLiteral.Float64)) => true
    case Negate(arg, _)                                                            => flexible(arg)
    case Binary(op, l, r, _)    => op.arithmetic && flexible(l) && flexible(r)
    case IfThenElse(_, yes, no) => flexible(yes) && flexible(no)
    case _                      => false

  private def widen(value: FlowExpr, target: FormosaType): FlowExpr = value match
    case Literal(literal)           => Literal(FlowOperator.widen(literal, target).getOrElse(literal))
    case Negate(arg, source)        => Negate(widen(arg, target), source)
    case Binary(op, l, r, source)   => Binary(op, widen(l, target), widen(r, target), source)
    case IfThenElse(test, yes, no)  => IfThenElse(test, widen(yes, target), widen(no, target))
    case other                      => other

  private def adapt(typed: Typed, target: Option[FormosaType]): Typed = (typed, target) match
    case ((value, Some(from)), Some(to)) if flexible(value) && widens(from, to) =>
      (if widenLiterals then widen(value, to) else value) -> Some(to)
    case _ => typed

  /** Give number literals on one side the type of the other side. */
  private def settle(left: Typed, right: Typed): (Typed, Typed) =
    val l = adapt(left, right._2)
    l -> adapt(right, l._2)

  /** Resolve expressions that share one type. An array literal becomes a list if another expression is one. */
  private def together(values: List[FlowExpr], env: Env, expected: Option[FormosaType]): List[Typed] =
    def open(value: FlowExpr): Boolean = value match
      case ArrayLiteral(_, None, _) => true
      case _                        => false
    val known = values.map(v => Option.unless(open(v))(expr(v, env, expected)))
    val target = known.flatten.flatMap(_._2).collectFirst { case list: ListOf => list }.orElse(expected)
    values.zip(known).map((v, typed) => typed.getOrElse(expr(v, env, target)))

  private def pair(left: FlowExpr, right: FlowExpr, env: Env, expected: Option[FormosaType]): (Typed, Typed) =
    val typed = together(List(left, right), env, expected)
    settle(typed(0), typed(1))

  /** Type written in a list literal. */
  private def written(tpe: FormosaType, source: Option[lang.SourceRef]): FormosaType = tpe match
    case Named(id) if domains.contains(id) => domains(id)
    case Array(element, size)              => Array(written(element, source), size)
    case ListOf(element)                   => ListOf(written(element, source))
    case FormosaType.Unit                  => throw FlowTypeError("A list can't hold unit values", source)
    case Named(id) if !structs.contains(id) => throw FlowTypeError(s"Unknown type '$id' in a list literal", source)
    case known                             => known

  private def listLiteral(items: List[FlowExpr], element: FormosaType, source: Option[lang.SourceRef], env: Env): Typed =
    val values = items.map { item =>
      val (value, tpe) = adapt(expr(item, env, Some(element)), Some(element))
      tpe.filter(_ != element).foreach { t =>
        throw FlowTypeError(s"A ${ListOf(element)} can't hold ${t.render}${conversion(t, element)}", source)
      }
      value
    }
    ArrayLiteral(values, Some(element), source) -> Some(ListOf(element))

  private val listFunctions = List("map", "filter", "fold", "take", "drop")

  private def method(call: Method, env: Env, expected: Option[FormosaType]): Typed =
    val Method(base, name, args, source, _) = call
    def invalid(message: String): Nothing = throw FlowTypeError(message, source)
    if !listFunctions.contains(name) then
      invalid(s"Unknown list function '$name'. Lists have length, ${listFunctions.mkString(", ")}")
    val (target, element) = expr(base, env) match
      case (value, Some(ListOf(t)))                             => value -> t
      case (ArrayLiteral(items, None, at), Some(Array(t, _)))   => ArrayLiteral(items, Some(t), at) -> t
      case (_, Some(other)) => invalid(s"'$name' needs a list, found ${other.render}")
      case (_, None)        => invalid(s"Cannot determine the type of the value before '.$name'")

    def function(arg: FlowExpr, params: List[FormosaType], result: Option[FormosaType]): (FlowExpr, FormosaType) =
      val sample = if params.size == 1 then "x => ..." else "(total, x) => ..."
      arg match
        case Lambda(names, body) if names.size == params.size =>
          val named = names.filter(_ != "_")
          named.diff(named.distinct).headOption.foreach(n => invalid(s"'$name' uses the name '$n' twice"))
          val scope = env ++ names.zip(params).filter(_._1 != "_")
          val (value, tpe) = adapt(expr(body, scope, result), result)
          val actual = tpe.getOrElse(invalid(s"Cannot determine the type that the function in '$name' gives"))
          Lambda(names, value) -> actual
        case _ => invalid(s"'$name' needs a function such as '$sample'")

    val (resolved, result) = (name, args) match
      case ("map", List(f)) =>
        val (body, tpe) = function(f, List(element), expected.collect { case ListOf(t) => t })
        if tpe == FormosaType.Unit then invalid("The function in 'map' gives no value. Use 'for' to run steps")
        List(body) -> ListOf(tpe)
      case ("filter", List(f)) =>
        val (body, tpe) = function(f, List(element), Some(Bool))
        if tpe != Bool then invalid(s"The function in 'filter' must give bool, found ${tpe.render}")
        List(body) -> ListOf(element)
      case ("fold", List(start, f)) =>
        val (initial, first) = adapt(expr(start, env, expected), expected)
        val total = first.getOrElse(invalid("Cannot determine the type of the first value in 'fold'"))
        val (body, tpe) = function(f, List(total, element), Some(total))
        if tpe != total then
          invalid(s"'fold' starts with ${total.render}, but its function gives ${tpe.render}${conversion(tpe, total)}")
        List(initial, body) -> total
      case ("take" | "drop", List(count)) =>
        val (value, tpe) = expr(count, env, Some(Int32))
        tpe.filter(_ != Int32).foreach(t => invalid(s"'$name' needs an int, found ${t.render}${conversion(t, Int32)}"))
        List(value) -> ListOf(element)
      case _ =>
        val needed = if name == "fold" then "a first value and a function" else "one argument"
        invalid(s"'$name' needs $needed, found ${args.size} argument(s)")
    Method(target, name, resolved, source, Some(result)) -> Some(result)

  private def operatorResult(
      op: String,
      result: Either[String, FormosaType],
      expected: Option[FormosaType],
      source: Option[lang.SourceRef]
  ): FormosaType =
    val tpe = result.fold(message => throw FlowTypeError(message, source), identity)
    expected.filter(_ != tpe).foreach { e =>
      throw FlowTypeError(s"Expected ${e.render}, but '$op' gives ${tpe.render}${conversion(tpe, e)}", source)
    }
    tpe

  private def conversion(from: FormosaType, to: FormosaType): String =
    if Set(from, to) == Set(Int32, Int64) then ". Convert with intToLong or longToInt"
    else if to == FormosaType.String && numeric(from) then ". Put a number into text with f\"{value}\""
    else if from == ListOf(to) || to == ListOf(from) then ". Put a single item in brackets to join it to a list"
    else
      List(from, to).collectFirst { case Array(element, _) =>
        s". An array has a fixed size. Write ${ListOf(element).render}[...] for a list"
      }.getOrElse("")

  private def expr(value: FlowExpr, env: Env, expected: Option[FormosaType] = None): Typed =
    val result = resolve(value, env, expected)
    expected.foreach(_ => check(result._2, expected))
    (result._2, expected) match
      case (Some(array: Array), Some(list: ListOf)) =>
        throw FlowTypeError(s"Expected ${list.render}, found ${array.render}${conversion(array, list)}", None)
      case _ => ()
    result

  private def resolve(value: FlowExpr, env: Env, expected: Option[FormosaType]): Typed = value match
    case Var(name) => value -> env.get(name)
    // An integer literal is an int by default and takes the long type when its destination asks for it.
    case Literal(literal) if widenLiterals && expected.exists(FlowOperator.widen(literal, _).isDefined) =>
      Literal(FlowOperator.widen(literal, expected.get).get) -> expected
    case Binary(op, l, r, source) =>
      val (left, right) = pair(l, r, env, expected.collect { case list: ListOf => list })
      val ((a, t), (b, u)) =
        if op.arithmetic && flexible(left._1) && flexible(right._1) then (adapt(left, expected), adapt(right, expected))
        else (left, right)
      for x <- t; y <- u if x != y do
        val hint = if x == FormosaType.String then conversion(y, x) else conversion(x, y)
        throw FlowTypeError(
          s"Both sides of '${op.token}' must have the same type, found ${x.render} and ${y.render}$hint",
          source
        )
      val result = t.orElse(u).map { tpe =>
        val checked = op.resultType(tpe).left.map(m => if tpe.isInstanceOf[Array] then m + conversion(tpe, tpe) else m)
        operatorResult(op.token, checked, expected, source)
      }
      Binary(op, a, b, source) -> result.orElse(Option.when(!op.arithmetic)(Bool))
    case Negate(arg, source) =>
      val (inner, tpe) = adapt(expr(arg, env), expected)
      val result = tpe.map { t =>
        val checked = if numeric(t) then Right(t) else Left(s"Operator '-' supports numbers, found ${t.render}")
        operatorResult("-", checked, expected, source)
      }
      Negate(inner, source) -> result
    case Format(parts, source, _) =>
      val typed = parts.map(expr(_, env))
      typed.flatMap(_._2).find(t => !(numeric(t) || t == Bool || t == FormosaType.String)).foreach { t =>
        throw FlowTypeError(s"f\"...\" accepts numbers, bool and string in braces, found ${t.render}", source)
      }
      val result = operatorResult("f\"...\"", Right(FormosaType.String), expected, source)
      // A missing type means an unknown name, which has its own error.
      val types = if typed.forall(_._2.isDefined) then typed.flatMap(_._2) else Nil
      Format(typed.map(_._1), source, types) -> Some(result)
    case Literal(v) =>
      val tpe = v match
        case FlowLiteral.Int32(_)         => Int32
        case FlowLiteral.Int64(_)         => Int64
        case FlowLiteral.Float32(_)       => Float32
        case FlowLiteral.Float64(_)       => Float64
        case FlowLiteral.Bool(_)          => Bool
        case FlowLiteral.Str(_)           => FormosaType.String
        case FlowLiteral.Unit             => FormosaType.Unit
        case FlowLiteral.Variant(d, _)    => d
        case FlowLiteral.Pattern(n, _, _) => sys.error(s"Unexpected case '$n'")
      value -> Some(tpe)
    case Field(Var(id), name) if domains.contains(id) && !env.contains(id) =>
      val domain = domains(id)
      Literal(variant(domain, name)) -> Some(domain)
    case Field(base, name) =>
      val (target, tpe) = expr(base, env)
      val field = tpe.collect { case Named(id) => id }.flatMap(structs.get).flatMap(_.fields.find(_.name == name))
      if tpe.exists(_.isInstanceOf[Finite]) then sys.error(s"An enum has no field '$name'")
      val length = tpe.collect {
        case _: (ListOf | Array) if name == "length" => Int32
        case list: ListOf => sys.error(s"${list.render} has no field '$name'. Use length, or call a list function")
      }
      Field(target, name) -> length.orElse(field.map(_.tpe))
    case call: Method => method(call, env, expected)
    case _: Lambda    => sys.error("A function can only be given to a list function such as 'map'")
    case Call(id, callee, args) =>
      val signature = signatures.get(callee)
      signature.foreach { (inputs, _) =>
        if inputs.exists(_.tpe.isInstanceOf[Finite]) && inputs.size != args.size then
          sys.error(s"Expected ${inputs.size} arguments for '$callee', found ${args.size}")
      }
      val resolved = args.zipWithIndex.map { (a, i) =>
        expr(a, env, signature.flatMap(_._1.lift(i)).map(_.tpe))._1
      }
      Call(id, callee, resolved) -> signature.map(_._2.tpe)
    case StructLiteral(fields) =>
      val definition = expected.collect { case Named(id) => id }.flatMap(structs.get).orElse {
        val candidates = structs.values.filter(_.fields.map(_.name).toSet == fields.map(_._1).toSet).toList
        candidates.headOption.filter(_ => candidates.size == 1)
      }
      val resolved = fields.map { (name, v) =>
        name -> expr(v, env, definition.flatMap(_.fields.find(_.name == name)).map(_.tpe))._1
      }
      StructLiteral(resolved) -> definition.map(d => Named(d.name))
    case StructUpdate(base, fields, source, _) =>
      def invalid(message: String): Nothing = throw FlowTypeError(message, source)
      val (target, tpe) = expr(base, env)
      val definition = tpe.map {
        case Named(id) if structs.contains(id) => structs(id)
        case other => invalid(s"'with' updates a struct, found ${other.render}")
      }
      val names = fields.map(_._1)
      names.diff(names.distinct).headOption.foreach(n => invalid(s"Field '$n' is updated more than once"))
      val resolved = fields.map { (name, v) =>
        val field = definition.map { d =>
          d.fields.find(_.name == name).getOrElse(invalid(s"Struct '${d.name}' has no field '$name'"))
        }
        val (updated, actual) = adapt(expr(v, env, field.map(_.tpe)), field.map(_.tpe))
        for f <- field; found <- actual if found != f.tpe do
          invalid(s"Field '$name' has type ${f.tpe.render}, found ${found.render}${conversion(found, f.tpe)}")
        name -> updated
      }
      for d <- definition; e <- expected if e != Named(d.name) do
        invalid(s"Expected ${e.render}, but this update gives ${d.name}")
      StructUpdate(target, resolved, source, definition) -> tpe
    case ArrayLiteral(items, Some(element), source) => listLiteral(items, written(element, source), source, env)
    case ArrayLiteral(items, None, source) if expected.exists(_.isInstanceOf[ListOf]) =>
      val element = expected.collect { case ListOf(t) => t }.get
      listLiteral(items, element, source, env)
    case ArrayLiteral(items, None, source) =>
      val element = expected.collect { case Array(t, _) => t }
      val values = items.map(expr(_, env, element))
      val inferred = element.orElse(values.headOption.flatMap(_._2))
      values.foreach(v => check(v._2, inferred))
      ArrayLiteral(values.map(_._1), None, source) -> inferred.map(Array(_, items.size))
    case Index(base, offset, source) =>
      val (target, tpe) = expr(base, env)
      Index(target, expr(offset, env, Some(Int32))._1, source) -> tpe.collect { case Array(t, _) => t; case ListOf(t) => t }
    case IfThenElse(condition, yes, no) =>
      val ((a, t), (b, u)) = pair(yes, no, env, expected)
      check(u, t)
      IfThenElse(expr(condition, env, Some(Bool))._1, a, b) -> t.orElse(u)
    case Match(base, arms, fallback, unit) =>
      val (target, tpe) = expr(base, env)
      val patterns = arms.map(_.pattern)
      val resolved = tpe match
        case Some(domain: Finite) =>
          val named = patterns.collect { case p: FlowLiteral.Pattern => p }
          val membership = named.headOption.exists(_.membership)
          def invalid(message: String): Nothing = throw FlowTypeError(message, named.headOption.flatMap(_.source))
          if !membership && fallback.isDefined then invalid(s"Enum match on $domain cannot use default")
          if named.size != patterns.size then invalid(s"Expected a variant of $domain")
          val names = named.map(_.name)
          names.diff(names.distinct).headOption.foreach(n => invalid(s"Duplicate variant '$domain.$n'"))
          val variants = names.map { name =>
            if !domain.variants.contains(name) then invalid(s"Unknown variant '$domain.$name'")
            FlowLiteral.Variant(domain, name)
          }
          val missing = domain.variants.diff(names)
          if !membership && missing.nonEmpty then
            invalid(s"Non-exhaustive match on $domain. Missing cases: ${missing.mkString(", ")}")
          variants
        case _ =>
          if patterns.exists(_.isInstanceOf[FlowLiteral.Pattern]) then
            sys.error("Named cases and membership require an enum operand")
          patterns
      val (bodies, other) = together(arms.map(_.body) ++ fallback, env, expected).splitAt(arms.size)
      val types = (bodies ++ other).flatMap(_._2).distinct
      if tpe.exists(_.isInstanceOf[Finite]) then
        if types.size > 1 then sys.error(s"Enum match branches must agree, found ${types.mkString(", ")}")
        if unit && types.exists(_ != FormosaType.Unit) then sys.error("Statement-form match branches must be unit")
      val result = types.headOption
      (bodies ++ other).foreach(b => check(b._2, result))
      Match(target, resolved.zip(bodies).map((p, b) => MatchArm(p, b._1)), other.headOption.map(_._1), unit) -> result
    case Do(region) =>
      val (stmts, scope) = statements(startingLiteral(region, expected), env)
      val (result, tpe) = expr(region.result, scope, expected)
      Do(FlowRegion(stmts, result)) -> tpe
    case Loop(bindings, body) =>
      val initial = bindings.map(b => b.name -> expr(b.initialValue, env))
      val nested = env ++ initial.flatMap((n, v) => v._2.map(n -> _))
      val (stmts, scope) = statements(body.statements, nested)
      val (result, tpe) = expr(body.result, scope)
      Loop(initial.map((n, v) => LoopBinding(n, v._1)), LoopBody(stmts, result)) -> tpe
    case Yield(v) =>
      val (result, tpe) = expr(v, env)
      Yield(result) -> tpe
    case Recur(args) => Recur(args.map(expr(_, env)._1)) -> None

  /** `var total = 0` takes the type of the output it is returned as. */
  private def startingLiteral(region: FlowRegion, expected: Option[FormosaType]): List[FlowStmt] =
    (region.result, expected) match
      case (Var(output), Some(target)) if widenLiterals =>
        val first = region.statements.indexWhere {
          case FlowStmt.Let(FlowBinding(name, _)) => name == output
          case _                                  => false
        }
        region.statements.zipWithIndex.map {
          case (FlowStmt.Let(FlowBinding(name, v)), i) if i == first && flexible(v) =>
            FlowStmt.Let(FlowBinding(name, widen(v, target)))
          case (FlowStmt.Let(FlowBinding(name, ArrayLiteral(items, None, source))), i) if i == first =>
            val element = Some(target).collect { case ListOf(t) => t }
            FlowStmt.Let(FlowBinding(name, ArrayLiteral(items, element, source)))
          case (other, _) => other
        }
      case _ => region.statements

  private def statement(stmt: FlowStmt, env: Env, output: Option[Port]): (FlowStmt, Env) = stmt match
    case FlowStmt.Discard(v) => FlowStmt.Discard(expr(v, env)._1) -> env
    case FlowStmt.Assign(name, v, source) =>
      val declared = env.get(name)
      val (body, tpe) = expr(v, env, declared)
      for d <- declared; t <- tpe if d != t do
        throw FlowTypeError(s"Variable '$name' has type ${d.render}, found ${t.render}${conversion(t, d)}", source)
      FlowStmt.Assign(name, body, source) -> tpe.fold(env)(t => env.updated(name, t))
    case FlowStmt.Branch(names, cond, yes, no) =>
      FlowStmt.Branch(names, expr(cond, env, Some(Bool))._1, block(yes, env), block(no, env)) -> env
    case FlowStmt.Repeat(names, cond, body) =>
      FlowStmt.Repeat(names, expr(cond, env, Some(Bool))._1, block(body, env)) -> env
    case loop @ FlowStmt.For(name, LoopSource.Items(items), _, body, source, _) =>
      val (values, tpe) = expr(items, env)
      val item = tpe.map {
        case ListOf(t)   => t
        case Array(t, _) => t
        case other =>
          throw FlowTypeError(s"'for' needs a range such as 0..10, a list or an array, found ${other.render}", source)
      }
      val inner = if name == "_" then env else item.fold(env - name)(t => env.updated(name, t))
      loop.copy(over = LoopSource.Items(values), body = block(body, inner), tpe = item) -> env
    case loop @ FlowStmt.For(name, LoopSource.Range(start, end), _, body, source, _) =>
      val ((low, from), (high, to)) = settle(expr(start, env), expr(end, env))
      def invalid(message: String): Nothing = throw FlowTypeError(message, source)
      (from ++ to).find(t => t != Int32 && t != Int64).foreach { t =>
        invalid(s"A 'for' range needs int or long bounds, found ${t.render}")
      }
      for a <- from; b <- to if a != b do
        invalid(s"Both bounds of a 'for' range must have the same type, found ${a.render} and ${b.render}${conversion(a, b)}")
      val tpe = from.orElse(to)
      val inner = if name == "_" then env else tpe.fold(env - name)(t => env.updated(name, t))
      loop.copy(over = LoopSource.Range(low, high), body = block(body, inner), tpe = tpe) -> env
    case FlowStmt.Let(FlowBinding(name, v)) =>
      val target = output.filter(_.name == name).map(_.tpe)
      val (body, tpe) = adapt(expr(v, env, target), target)
      for expected <- target; found <- tpe if found != expected do
        val message = s"Output '$name' has type ${expected.render}, found ${found.render}${conversion(found, expected)}"
        throw FlowTypeError(message, None)
      body match
        case ArrayLiteral(Nil, None, source) if tpe.isEmpty =>
          throw FlowTypeError(s"Write the type of the empty list '$name', such as list<int>[]", source)
        case _ => ()
      FlowStmt.Let(FlowBinding(name, body)) -> tpe.fold(env - name)(t => env.updated(name, t))

  private def block(value: FlowBlock, env: Env): FlowBlock =
    FlowBlock(statements(value.statements, env)._1, value.values)

  private def statements(
      stmts: List[FlowStmt],
      env: Env,
      output: Option[Port] = None
  ): (List[FlowStmt], Env) =
    var scope = env
    val result = stmts.map { stmt =>
      val (resolved, next) = statement(stmt, scope, output)
      scope = next
      resolved
    }
    result -> scope

  private def test(c: CallableTest): CallableTest =
    var env: Env = Map.empty
    val stmts = c.statements.map {
      case TestStmt.Flow(stmt) =>
        val (resolved, next) = statement(stmt, env, None)
        env = next
        TestStmt.Flow(resolved)
      case TestStmt.Expect(TestAssertion.Bool(v), source) =>
        TestStmt.Expect(TestAssertion.Bool(expr(v, env, Some(Bool))._1), source)
      case TestStmt.Expect(TestAssertion.Compare(lhs, op, rhs), source) =>
        // A list on the right decides the type of a literal on the left.
        val left = lhs match
          case ArrayLiteral(_, None, _) => together(List(lhs, rhs), env, None).head
          case _                        => expr(lhs, env)
        val ((a, t), (b, u)) = settle(left, expr(rhs, env, left._2.filter(_ => !flexible(left._1))))
        check(u, t)
        if t.exists(_.isInstanceOf[Finite]) && op != TestCompareOp.Eq && op != TestCompareOp.Neq then
          sys.error("Enum values do not support ordering")
        TestStmt.Expect(TestAssertion.Compare(a, op, b), source)
    }
    c.copy(statements = stmts)

  private def flowTest(c: CallableTest): CallableTest =
    try test(c)
    catch
      case error: FlowTypeError => throw error.copy(message = s"Test '${c.name}': ${error.message}")

  /** Literals keep their written type, so only struct updates change and existing block digests stay the same. */
  def blockTest(c: CallableTest): CallableTest =
    val resolved = new EnumResolver(domains, structs, signatures, widenLiterals = false).test(c)
    lang.TypeDependencies.visit(resolved) { case _: FlowLiteral.Variant =>
      sys.error("Enums are unsupported in generated block tests")
    }
    resolved

  def apply(flow: Flow): Flow =
    val env = flow.inputs.map(p => p.name -> p.tpe).toMap
    val (body, _) = statements(flow.statements, env, Some(flow.output))
    flow.copy(statements = body, tests = flow.tests.map(flowTest))
