package lang.parser

import lang.model.{FormosaType, Port}
import lang.model.FormosaType.*
import lang.model.flow.*
import lang.model.flow.Flow.*
import lang.model.flow.FlowExpr.*
import lang.model.test.{TestAssertion, TestCompareOp, TestStmt}

private[parser] final case class EnumMatchError(message: String, source: Option[lang.SourceRef])
    extends RuntimeException(message)

/** Resolve contextual variant names before normalization, including in test expressions. Track the types needed for
  * enum checking without changing scalar coercion rules.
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

  private def expr(value: FlowExpr, env: Env, expected: Option[FormosaType] = None): Typed =
    val result = resolve(value, env, expected)
    expected.foreach(_ => check(result._2, expected))
    result

  private def resolve(value: FlowExpr, env: Env, expected: Option[FormosaType]): Typed = value match
    case Var(name) => value -> env.get(name)
    // An integer literal is an int by default and takes the long type when its destination asks for it.
    case Literal(FlowLiteral.Int32(n)) if widenLiterals && expected.contains(Int64) => Literal(FlowLiteral.Int64(n)) -> Some(Int64)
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
      Field(target, name) -> field.map(_.tpe)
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
    case ArrayLiteral(items) =>
      val element = expected.collect { case Array(t, _) => t }
      val values = items.map(expr(_, env, element))
      val inferred = element.orElse(values.headOption.flatMap(_._2))
      values.foreach(v => check(v._2, inferred))
      ArrayLiteral(values.map(_._1)) -> inferred.map(Array(_, items.size))
    case Index(base, offset) =>
      val (target, tpe) = expr(base, env)
      Index(target, expr(offset, env, Some(Int32))._1) -> tpe.collect { case Array(t, _) => t }
    case IfThenElse(condition, yes, no) =>
      val (a, t) = expr(yes, env, expected)
      val (b, u) = expr(no, env, expected)
      check(u, t)
      IfThenElse(expr(condition, env, Some(Bool))._1, a, b) -> t.orElse(u)
    case Match(base, arms, fallback, unit) =>
      val (target, tpe) = expr(base, env)
      val patterns = arms.map(_.pattern)
      val resolved = tpe match
        case Some(domain: Finite) =>
          val named = patterns.collect { case p: FlowLiteral.Pattern => p }
          val membership = named.headOption.exists(_.membership)
          def invalid(message: String): Nothing = throw EnumMatchError(message, named.headOption.flatMap(_.source))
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
      val bodies = arms.map(a => expr(a.body, env, expected))
      val other = fallback.map(expr(_, env, expected))
      val types = (bodies ++ other).flatMap(_._2).distinct
      if tpe.exists(_.isInstanceOf[Finite]) then
        if types.size > 1 then sys.error(s"Enum match branches must agree, found ${types.mkString(", ")}")
        if unit && types.exists(_ != FormosaType.Unit) then sys.error("Statement-form match branches must be unit")
      val result = types.headOption
      (bodies ++ other).foreach(b => check(b._2, result))
      Match(target, resolved.zip(bodies).map((p, b) => MatchArm(p, b._1)), other.map(_._1), unit) -> result
    case Do(region) =>
      val (stmts, scope) = statements(region.statements, env)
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

  private def statement(stmt: FlowStmt, env: Env, output: Option[Port]): (FlowStmt, Env) = stmt match
    case FlowStmt.Discard(v) => FlowStmt.Discard(expr(v, env)._1) -> env
    case FlowStmt.Let(FlowBinding(name, v)) =>
      val (body, tpe) = expr(v, env, output.filter(_.name == name).map(_.tpe))
      FlowStmt.Let(FlowBinding(name, body)) -> tpe.fold(env - name)(t => env.updated(name, t))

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
        val (a, t) = expr(lhs, env)
        val (b, u) = expr(rhs, env, t)
        check(u, t)
        if t.exists(_.isInstanceOf[Finite]) && op != TestCompareOp.Eq && op != TestCompareOp.Neq then
          sys.error("Enum values do not support ordering")
        TestStmt.Expect(TestAssertion.Compare(a, op, b), source)
    }
    c.copy(statements = stmts)

  def validateBlockTest(c: CallableTest): Unit =
    // Enum names are the only thing this pass rewrites once literals keep their written type.
    if new EnumResolver(domains, structs, signatures, widenLiterals = false).test(c) != c then sys.error("Enums are unsupported in generated block tests")

  def apply(flow: Flow): Flow =
    val env = flow.inputs.map(p => p.name -> p.tpe).toMap
    val (body, _) = statements(flow.statements, env, Some(flow.output))
    flow.copy(statements = body, tests = flow.tests.map(test))
