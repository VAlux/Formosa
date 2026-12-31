package lang.types

import lang.SourceRef
import lang.model.FormosaType
import lang.model.FormosaType.*
import lang.model.flow.*
import lang.model.flow.Flow.*
import lang.model.flow.FlowExpr.*
import lang.model.test.{TestAssertion, TestCompareOp, TestStmt}
import lang.types.TypeChecker.*
import lang.types.TypeError.{hint, numeric}

import scala.collection.mutable.ListBuffer

/** Gives every expression of one flow or test a type, or reports why it has none.
  *
  * Checking is bidirectional. [[infer]] works out a type from the expression, and [[check]] compares the expression
  * with a type that is already known. Signatures supply most known types, so nothing is inferred across flows. The
  * rules are listed in CAPABILITIES.md.
  *
  * The result is the same tree with contextual names and literals resolved. Types are recorded in [[NodeInfo]].
  *
  * @param owner
  *   name used in messages
  * @param recursive
  *   whether the flow may call itself, which needs a termination measure
  * @param inTest
  *   whether this is a test of `owner`, which may call it
  */
final class TypeChecker(
    table: TypeTable,
    owner: String,
    recursive: Boolean = false,
    inTest: Boolean = false
):
  private var errors = ListBuffer.empty[TypeError]

  private def report(message: String, source: Option[SourceRef]): Unit = errors += TypeError(message, source)

  private def failed(message: String, at: FlowExpr): (FlowExpr, Kind) =
    report(message, at.info.source)
    at -> Kind.Failed

  /** Runs `body` and returns its errors instead of reporting them. */
  private def attempt[A](body: => A): (A, List[TypeError]) =
    val outer = errors
    errors = ListBuffer.empty
    try
      val result = body
      result -> errors.toList
    finally errors = outer

  // ───── entry points ────────────────────────────────────────────────────────

  def flow(source: Flow): (Flow, List[TypeError]) =
    val scope = Scope(source.inputs.map(p => p.name -> kind(p.tpe)).toMap)
    val output = source.output
    val wanted = Want(output.tpe, found => s"Output '${output.name}' has type ${output.tpe.render}, found $found")
    val result = Option.when(output.tpe != FormosaType.Unit && kind(output.tpe) != Kind.Failed)(output.name -> wanted)
    val (body, end) = statements(source.statements, scope, result)
    result.filterNot((name, _) => end.names.contains(name)).foreach { (name, _) =>
      report(s"Flow '$owner' never assigns its output '$name'", None)
    }
    source.copy(statements = body) -> errors.toList

  def test(source: CallableTest): (CallableTest, List[TypeError]) =
    var scope = Scope(Map.empty)
    val body = source.statements.map {
      case TestStmt.Flow(stmt) =>
        val (checked, next) = statement(stmt, scope, None)
        scope = next
        TestStmt.Flow(checked)
      case TestStmt.Expect(TestAssertion.Bool(value), text) =>
        val wanted = Want(FormosaType.Bool, found => s"'expect' needs bool, found $found")
        TestStmt.Expect(TestAssertion.Bool(check(value, wanted, scope)), text)
      case TestStmt.Expect(TestAssertion.Compare(left, op, right), text) =>
        val operator = operatorOf(op)
        val (List(a, b), tpe) = agree(List(left, right), scope, sides(operator)): @unchecked
        tpe match
          case Kind.Known(t) if operator.equality =>
            if t == FormosaType.Unit then report("'expect' can't compare calls that give no value", left.info.source)
          case Kind.Known(t) => operator.resultType(t).left.foreach(report(_, left.info.source))
          case _             => ()
        TestStmt.Expect(TestAssertion.Compare(a, op, b), text)
    }
    source.copy(statements = body) -> errors.toList.map(e => e.copy(message = s"Test '${source.name}': ${e.message}"))

  // ───── types ───────────────────────────────────────────────────────────────

  /** An undeclared type already has its own error where it is written. */
  private def kind(tpe: FormosaType): Kind =
    if table.undeclared(tpe).isDefined || !table.complete(tpe) then Kind.Failed else Kind.Known(table.resolve(tpe))

  private def record(node: FlowExpr, result: Kind): NodeInfo =
    val tpe = result match
      case Kind.Known(t) => Some(t)
      case _             => None
    node.info.copy(tpe = tpe)

  private def literalType(literal: FlowLiteral): FormosaType = literal match
    case FlowLiteral.Int32(_)          => Int32
    case FlowLiteral.Int64(_)          => Int64
    case FlowLiteral.Float32(_)        => Float32
    case FlowLiteral.Float64(_)        => Float64
    case FlowLiteral.Bool(_)           => Bool
    case FlowLiteral.Str(_)            => FormosaType.String
    case FlowLiteral.Unit              => FormosaType.Unit
    case FlowLiteral.Variant(d, _)     => d
    case FlowLiteral.Pattern(id, _, _) => sys.error(s"Unexpected case '$id'")

  private def accepts(tpe: FormosaType, literal: FlowLiteral): Boolean =
    literalType(literal) == tpe || FlowOperator.widen(literal, tpe).isDefined

  /** Type of an expression that consists only of number literals. Such an expression can take a wider type. */
  private def literalNumber(value: FlowExpr): Option[FormosaType] = value match
    case Literal(literal)                            => Some(literalType(literal)).filter(numeric)
    case Negate(arg, _)                              => literalNumber(arg)
    case Binary(op, left, right, _) if op.arithmetic => widest(List(left, right))
    case IfThenElse(_, yes, no)                      => widest(List(yes, no))
    case _                                           => None

  /** From the narrowest to the widest. */
  private val numbers = List(Int32, Int64, Float32, Float64)

  private def widest(values: List[FlowExpr]): Option[FormosaType] =
    val types = values.map(literalNumber)
    Option.when(types.forall(_.isDefined))(types.flatten.maxBy(numbers.indexOf(_)))

  private def brackets(value: FlowExpr): Boolean = value match
    case ArrayLiteral(_, None, _) => true
    case _                        => false

  /** Whether the type of `value` follows its context. */
  private def open(value: FlowExpr): Boolean = brackets(value) || literalNumber(value).isDefined

  private def fits(value: FlowExpr, tpe: FormosaType): Boolean =
    literalNumber(value).exists(holds(tpe, _)) || (brackets(value) && !numeric(tpe))

  /** Whether number literals of type `found` can be a `tpe`. Every number type can hold an `int` literal, so a type
    * parameter accepts one.
    */
  private def holds(tpe: FormosaType, found: FormosaType): Boolean = tpe match
    case _: Param => found == Int32
    case _        => numeric(tpe)

  // ───── agreement ───────────────────────────────────────────────────────────

  /** Checks expressions that share one type. `describe` gives the message for two types that differ. The type is
    * unknown after a mistake, so that nothing else is reported about it.
    */
  private def agree(
      values: List[FlowExpr],
      scope: Scope,
      describe: (String, String) => String
  ): (List[FlowExpr], Kind) =
    def against(tpe: FormosaType, chosen: Int, results: Map[Int, FlowExpr]): (List[FlowExpr], Kind) =
      val before = errors.size
      val checked = values.zipWithIndex.map { (value, i) =>
        results.getOrElse(
          i, {
            val say = (found: String) => if i < chosen then describe(found, tpe.render) else describe(tpe.render, found)
            check(value, Want(tpe, say), scope)
          }
        )
      }
      checked -> (if errors.size == before then Kind.Known(tpe) else Kind.Failed)

    widest(values) match
      case Some(tpe) => against(tpe, 0, Map.empty)
      case None =>
        val order = values.zipWithIndex
        val candidates = order.filterNot((value, _) => open(value)) match
          case Nil  => order.take(1)
          case some => some
        var results = Map.empty[Int, FlowExpr]
        var never = false
        val chosen = candidates.iterator
          .map { (value, i) =>
            val (result, tpe) = infer(value, scope)
            results = results.updated(i, result)
            tpe -> i
          }
          .find((tpe, _) => tpe != Kind.Never)
        chosen match
          case Some((Kind.Known(tpe), i)) => against(tpe, i, results)
          case Some(_)                    =>
            // The first error is enough. Look for others in the remaining values, but don't compare types.
            order.map((value, i) => results.getOrElse(i, tolerate(value, scope))) -> Kind.Failed
          case None if results.size == values.size => values.indices.toList.map(results) -> Kind.Never
          case None =>
            val rest = order.filterNot((_, i) => results.contains(i))
            val (checked, tpe) = agree(rest.map(_._1), scope, describe)
            val all = results ++ rest.map(_._2).zip(checked)
            values.indices.toList.map(all) -> tpe

  /** Reports errors inside a value whose type is unknown because of an earlier error. */
  private def tolerate(value: FlowExpr, scope: Scope): FlowExpr =
    if open(value) || value.isInstanceOf[StructLiteral | Lambda] then value else infer(value, scope)._1

  private def sides(op: FlowOperator): (String, String) => String =
    (left, right) => s"Both sides of '${op.token}' must have the same type, found $left and $right"

  // ───── checking against a known type ───────────────────────────────────────

  private def mismatch(value: FlowExpr, want: Want, found: FormosaType): Unit =
    def gives(op: String) = s"Expected ${want.tpe.render}, but '$op' gives ${found.render}"
    val message = value match
      case Binary(op, _, _, _) => gives(op.token)
      case Negate(_, _)        => gives("-")
      case _: Format           => gives("f\"...\"")
      case _                   => want.say(found.render)
    report(message + hint(found, want.tpe), value.info.source)

  private def check(value: FlowExpr, want: Want, scope: Scope): FlowExpr =
    given NodeInfo = value.info.copy(tpe = Some(want.tpe))
    value match
      case Literal(literal) if numeric(literalType(literal)) && accepts(want.tpe, literal) =>
        Literal(FlowOperator.widen(literal, want.tpe).getOrElse(literal))
      case Literal(literal: FlowLiteral.Int32) if want.tpe.isInstanceOf[Param] => Literal(literal)
      case StructLiteral(fields) =>
        table.struct(want.tpe) match
          case Some(definition) => structValue(value, fields, definition, want.tpe, scope)
          case None =>
            report(want.say("a struct value"), value.info.source)
            value
      case ArrayLiteral(items, None, source) =>
        def held(element: FormosaType) =
          val item = Want(element, found => s"A ${want.tpe.render} can't hold $found")
          items.map(check(_, item, scope))
        want.tpe match
          case ListOf(element) => ArrayLiteral(held(element), Some(element), source)
          case Array(element, size) =>
            if items.size != size then
              report(s"Expected ${want.tpe.render}, found an array of ${items.size} item(s)", value.info.source)
            ArrayLiteral(held(element), None, source)
          case _ if items.isEmpty =>
            report(want.say("an empty list"), value.info.source)
            value
          case _ => switch(value, want, scope)
      case IfThenElse(cond, yes, no) if value.info.keyword.isEmpty =>
        IfThenElse(condition(cond, "An 'if' condition", scope), check(yes, want, scope), check(no, want, scope))
      case Match(_, _, _, false) => matching(value.asInstanceOf[Match], Some(want), scope)._1
      case Do(region) =>
        val name = region.result match
          case Var(id) => Some(id -> want)
          case _       => None
        val (stmts, inner) = statements(region.statements, scope, name)
        Do(FlowRegion(stmts, check(region.result, want, inner)))
      case loop: Loop   => looping(loop, Some(want), scope)._1
      case Yield(inner) => Yield(check(inner, want, scope))
      case Binary(op, left, right, source) if pushes(op, left, right, want.tpe) =>
        Binary(op, check(left, want, scope), check(right, want, scope), source)
      case Negate(arg, source) if literalNumber(arg).exists(holds(want.tpe, _)) =>
        Negate(check(arg, want, scope), source)
      case Method(target, name @ ("map" | "fold"), args, _, _) =>
        val (result, tpe) = method(value.asInstanceOf[Method], Some(want), scope)
        compare(value, result, tpe, want)
      case call: Call =>
        val (result, tpe) = calling(call, scope, Some(want))
        compare(value, result, tpe, want)
      case _ => switch(value, want, scope)

  /** Whether the operands can be checked against the expected result, because both have its type. */
  private def pushes(op: FlowOperator, left: FlowExpr, right: FlowExpr, tpe: FormosaType): Boolean =
    val literals = widest(List(left, right)).exists(holds(tpe, _))
    op.arithmetic && table.supports(tpe, Use.Operator(op)) && (literals || tpe.isInstanceOf[ListOf])

  /** The only place that compares two types. They have to be equal, so there are no hidden conversions. */
  private def switch(value: FlowExpr, want: Want, scope: Scope): FlowExpr =
    val (result, tpe) = infer(value, scope)
    compare(value, result, tpe, want)

  private def compare(value: FlowExpr, result: FlowExpr, tpe: Kind, want: Want): FlowExpr =
    tpe match
      case Kind.Known(found) if found != want.tpe => mismatch(value, want, found)
      case _                                      => ()
    result

  private def condition(value: FlowExpr, what: String, scope: Scope): FlowExpr =
    check(value, Want(Bool, found => s"$what must be bool, found $found"), scope)

  /** Checks a value against a type from a signature or a field, which can be undeclared. */
  private def checkDeclared(value: FlowExpr, tpe: FormosaType, say: String => String, scope: Scope): FlowExpr =
    kind(tpe) match
      case Kind.Known(known) => check(value, Want(known, say), scope)
      case _                 => tolerate(value, scope)

  // ───── inference ───────────────────────────────────────────────────────────

  private def infer(value: FlowExpr, scope: Scope): (FlowExpr, Kind) =
    /** A node of the given type. */
    def give(tpe: Kind)(build: NodeInfo ?=> FlowExpr): (FlowExpr, Kind) = build(using record(value, tpe)) -> tpe
    def known(tpe: FormosaType)(build: NodeInfo ?=> FlowExpr): (FlowExpr, Kind) = give(Kind.Known(tpe))(build)

    value match
      case Var(name) =>
        scope.names.get(name) match
          case Some(Kind.Known(_: Function)) =>
            failed(s"'$name' is a function here, so it can only be called or given to a flow", value)
          case Some(tpe)                         => give(tpe)(Var(name))
          case None if value.info.source.isEmpty =>
            // Lowering reads the output at the end of a body with statements such as 'while'.
            report(s"Flow '$owner' never assigns its output '$name'", None)
            value -> Kind.Failed
          case None => failed(s"Unknown name '$name'", value)
      case Literal(literal) => known(literalType(literal))(Literal(literal))
      case Format(parts, source, _) =>
        val typed = parts.map(infer(_, scope))
        val types = typed.zip(parts).flatMap {
          case ((_, Kind.Known(t)), part) =>
            if !table.supports(t, Use.Text) then
              report(
                s"f\"...\" accepts numbers, bool and string in braces, found ${t.render}" +
                  hint(t, FormosaType.String),
                part.info.source
              )
            Some(t)
          case _ => None
        }
        known(FormosaType.String)(Format(typed.map(_._1), source, types))
      case call: Call            => calling(call, scope)
      case StructLiteral(fields) => structLiteral(value, fields, scope)
      case update: StructUpdate  => updating(update, scope)
      case ArrayLiteral(items, Some(written), source) =>
        val element = table.resolve(written)
        table.undeclared(written) match
          case Some(id)                   => failed(s"Unknown type '$id' in a list literal", value)
          case None if !table.complete(written) => value -> Kind.Failed
          case None if holdsUnit(element) => failed("A list can't hold unit values", value)
          case None =>
            val item = Want(element, found => s"A ${ListOf(element).render} can't hold $found")
            known(ListOf(element))(ArrayLiteral(items.map(check(_, item, scope)), Some(element), source))
      case ArrayLiteral(Nil, None, _) => failed("Write the type of an empty list, such as list<int>[]", value)
      case ArrayLiteral(items, None, source) =>
        val (checked, tpe) =
          agree(items, scope, (a, b) => s"Items in brackets must have the same type, found $a and $b")
        tpe match
          case Kind.Known(FormosaType.Unit) => failed("An array can't hold unit values", value)
          case Kind.Known(element)          => known(Array(element, items.size))(ArrayLiteral(checked, None, source))
          case _                            => give(Kind.Failed)(ArrayLiteral(checked, None, source))
      case field: Field => fieldOf(field, scope)
      case call: Method => method(call, None, scope)
      case _: Lambda    => 
        failed("A function can only be given to a list function or to an input that takes one", value)
      case Index(target, index, source) =>
        val (base, tpe) = infer(target, scope)
        val offset = check(index, Want(Int32, found => s"An index must be int, found $found"), scope)
        val element = tpe match
          case Kind.Known(Array(t, _)) => Kind.Known(t)
          case Kind.Known(ListOf(t))   => Kind.Known(t)
          case Kind.Known(other) =>
            val message = s"Only an array or a list has an index, found ${other.render}"
            report(opaque(other, "it has no items").getOrElse(message), value.info.source)
            Kind.Failed
          case other => other
        give(element)(Index(base, offset, source))
      case Binary(op, left, right, source) =>
        val (List(a, b), operand) = agree(List(left, right), scope, sides(op)): @unchecked
        val result = operand match
          case Kind.Known(tpe) =>
            resultOf(op, tpe) match
              case Right(t) => Kind.Known(t)
              case Left(message) =>
                val advice = tpe match
                  case Array(element, _) if op == FlowOperator.Add => TypeError.fixedSize(element)
                  case _                                           => ""
                report(message + advice, value.info.source)
                Kind.Failed
          case _ => if op.arithmetic then Kind.Failed else Kind.Known(Bool)
        give(result)(Binary(op, a, b, source))
      case Negate(arg, source) =>
        val (inner, tpe) = infer(arg, scope)
        tpe match
          case Kind.Known(t) if !table.supports(t, Use.Negate) =>
            failed(s"Operator '-' supports numbers, found ${t.render}", value)
          case _ => give(tpe)(Negate(inner, source))
      case IfThenElse(cond, yes, no) =>
        value.info.keyword match
          case Some(word) =>
            val operand =
              Want(Bool, found => s"'$word' needs bool${if word == "not" then "" else " on both sides"}, found $found")
            def side(e: FlowExpr) = check(e, operand, scope)
            known(Bool)(IfThenElse(side(cond), side(yes), side(no)))
          case None =>
            val test = condition(cond, "An 'if' condition", scope)
            val say = (a: String, b: String) => s"Both branches of an 'if' must have the same type, found $a and $b"
            val (List(a, b), tpe) = agree(List(yes, no), scope, say): @unchecked
            give(tpe)(IfThenElse(test, a, b))
      case found: Match => matching(found, None, scope)
      case Do(region) =>
        val (stmts, inner) = statements(region.statements, scope, None)
        val (result, tpe) = infer(region.result, inner)
        give(tpe)(Do(FlowRegion(stmts, result)))
      case loop: Loop => looping(loop, None, scope)
      case Yield(inner) =>
        val (result, tpe) = infer(inner, scope)
        give(tpe)(Yield(result))
      case Recur(args) =>
        // Without a loop there are no bindings. FlowSemanticChecker reports the misplaced 'recur'.
        val bindings = scope.recur.getOrElse(Nil)
        if scope.recur.exists(_.size != args.size) then
          report(
            s"'recur' in flow '$owner' expects ${bindings.size} argument(s) to match loop-carried bindings, " +
              s"got ${args.size}",
            value.info.source
          )
        val checked = args.zipAll(bindings.map(Some(_)), null, None).takeWhile(_._1 != null).map {
          case (arg, Some((name, Kind.Known(tpe)))) =>
            check(arg, Want(tpe, found => s"'recur' needs ${tpe.render} for '$name', found $found"), scope)
          case (arg, _) => tolerate(arg, scope)
        }
        give(Kind.Never)(Recur(checked))

  private def resultOf(op: FlowOperator, operand: FormosaType): Either[String, FormosaType] =
    if table.supports(operand, Use.Operator(op)) then Right(if op.arithmetic then operand else Bool)
    else if !op.equality then op.resultType(operand)
    else
      val reason = operand match
        case Bytes | FormosaType.Unit => ""
        case _                        => ", because it holds bytes"
      Left(s"Operator '${op.token}' can't compare ${operand.render}$reason")

  private def holdsUnit(tpe: FormosaType): Boolean = tpe match
    case FormosaType.Unit  => true
    case Array(element, _) => holdsUnit(element)
    case ListOf(element)   => holdsUnit(element)
    case Applied(_, args)  => args.exists(holdsUnit)
    case _                 => false

  private def calling(call: Call, scope: Scope, want: Option[Want] = None): (FlowExpr, Kind) = call.callee match
    case FunctionCall(input) =>
      functionOf(input, scope) match
        case Some(tpe) => functionCall(call, tpe, scope)
        case None =>
          // Its type has an error, or an input of an inner function hides it.
          if scope.names.get(input).exists(_ != Kind.Failed) then
            report(s"'$input' is a value here, so it can't be called", call.info.source)
          call.copy(args = call.args.map(tolerate(_, scope)))(using call.info) -> Kind.Failed
    case _ => callingFlow(call, scope, want)

  private def callingFlow(call: Call, scope: Scope, want: Option[Want]): (FlowExpr, Kind) =
    val Call(id, callee, args) = call
    def unusable(message: String): (FlowExpr, Kind) =
      report(message, call.info.source)
      Call(id, callee, args.map(tolerate(_, scope)))(using call.info) -> Kind.Failed
    val ownTest = inTest && callee == owner
    val place = if inTest then "" else s" referenced in flow '$owner'"
    if callee.equalsIgnoreCase("Main") && !ownTest then
      unusable(s"Flow 'Main' cannot be called from ${if inTest then "a test" else s"flow '$owner'"}")
    else if callee == owner && !recursive && !ownTest then unusable(s"Recursive calls to flow '$owner' are unsupported")
    else
      table.callable(callee) match
        case None =>
          val advice = table.suggestions(callee).map(name => s"'$name'")
          val hint = if advice.isEmpty then "" else s". Did you mean ${advice.mkString(" or ")}?"
          unusable(s"Unknown static asset, builtin, generated callable, or flow '$callee'$place$hint")
        case Some(signature) if signature.isTemplate => genericCall(call, signature, want, scope)
        case Some(Signature(inputs, output, _)) =>
          if inputs.size != args.size then
            wrongCount(call, inputs.size)
          val checked = args.zipWithIndex.map { (arg, i) =>
            inputs.lift(i) match
              case Some(port) =>
                val tpe = table.resolve(port.tpe).render
                checkDeclared(
                  arg,
                  port.tpe,
                  found => s"Expected $tpe for '${port.name}' of '$callee', found $found",
                  scope
                )
              case None => tolerate(arg, scope)
          }
          val tpe = kind(output.tpe)
          Call(id, callee, checked)(using record(call, tpe)) -> tpe

  /** Name of a callee as written. */
  private def shownName(call: Call): String = call.callee match
    case FunctionCall(input) => input
    case name                => name

  /** Type of a function input in scope. */
  private def functionOf(name: String, scope: Scope): Option[Function] = scope.names.get(name) match
    case Some(Kind.Known(tpe: Function)) => Some(tpe)
    case _                               => None

  /** A call to a function that the flow takes as an input. */
  private def functionCall(call: Call, tpe: Function, scope: Scope): (FlowExpr, Kind) =
    if tpe.inputs.size != call.args.size then wrongCount(call, tpe.inputs.size)
    val checked = call.args.zipWithIndex.map { (arg, i) =>
      tpe.inputs.lift(i) match
        case Some(t) =>
          check(arg, Want(t, found => s"Expected ${t.render} for input ${i + 1} of '${shownName(call)}', found $found"), scope)
        case None => tolerate(arg, scope)
    }
    val result = Kind.Known(tpe.output)
    call.copy(args = checked)(using record(call, result)) -> result

  private def wrongCount(call: Call, size: Int): Unit =
    val needed = if size == 1 then "1 argument" else s"$size arguments"
    report(s"'${shownName(call)}' needs $needed, found ${call.args.size}", call.info.source)

  /** A call to a generic flow. Its types are never written, so they follow from the arguments and the context. */
  private def genericCall(call: Call, signature: Signature, want: Option[Want], scope: Scope): (FlowExpr, Kind) =
    val Call(id, callee, args) = call
    val Signature(inputs, output, params) = signature
    if inputs.size != args.size then
      wrongCount(call, inputs.size)
      val functions = inputs.map(_.tpe.isInstanceOf[Function]).padTo(args.size, false)
      val rest = args.zip(functions).map((arg, isFunction) => if isFunction then arg else tolerate(arg, scope))
      Call(id, callee, rest)(using call.info) -> Kind.Failed
    else
      val slots = inputs.zip(args).map { (port, arg) =>
        Slot(port.name, port.tpe, arg, tpe => found => s"Expected $tpe for '${port.name}' of '$callee', found $found")
      }
      def unsolved(param: String): String =
        val problem = s"Can't tell which type '$param' of '$callee' is"
        if !FormosaType.params(output.tpe).contains(param) then
          s"$problem. Write the type of the value, such as list<int>[]"
        else
          val sample = params.map { name =>
            val list = slots.exists(s => s.declared == Param(name) && brackets(s.value))
            name -> (if list then ListOf(Int32) else Int32)
          }
          val example = FormosaType.substitute(output.tpe, sample.toMap).render
          s"$problem. Write it on the binding, such as x: $example = ..."
      val expected = want.map(w => table.resolve(output.tpe) -> w.tpe)
      val (checked, types) = solve(callee, params, slots, expected, unsolved, call.info.source, scope)
      val tpe = types match
        case Some(found) => kind(FormosaType.substitute(output.tpe, params.zip(found).toMap))
        case None        => Kind.Failed
      val info = record(call, tpe).copy(types = types.getOrElse(Nil))
      Call(id, callee, checked)(using info) -> tpe

  /** A type parameter stands for any type, so nothing in a value of it can be read. */
  private def opaque(tpe: FormosaType, limit: String): Option[String] = tpe match
    case Param(name) => Some(s"'$name' can be any type, so $limit")
    case _           => None

  // ───── structs ─────────────────────────────────────────────────────────────

  private def structValue(
      value: FlowExpr,
      fields: List[(String, FlowExpr)],
      definition: StructDef,
      tpe: FormosaType,
      scope: Scope
  ): FlowExpr =
    val names = fields.map(_._1)
    val missing = definition.fields.map(_.name).diff(names)
    val source = value.info.source
    names.diff(names.distinct).distinct.foreach(n => report(s"Field '$n' appears more than once", source))
    if missing.nonEmpty then
      report(s"Struct '${definition.name}' also needs ${missing.map(n => s"'$n'").mkString(", ")}", source)
    val checked = fields.map { (name, field) =>
      name -> (definition.fields.find(_.name == name) match
        case Some(f) => checkDeclared(field, f.tpe, fieldMessage(name, f.tpe), scope)
        case None =>
          report(s"Struct '${definition.name}' has no field '$name'", field.info.source.orElse(source))
          tolerate(field, scope)
      )
    }
    StructLiteral(checked)(using value.info.copy(tpe = Some(tpe)))

  /** A value of a struct whose type parameters follow from the fields. */
  private def genericValue(
      value: FlowExpr,
      fields: List[(String, FlowExpr)],
      definition: StructDef,
      scope: Scope
  ): (FlowExpr, Kind) =
    val slots = fields.map { (name, field) =>
      val declared = definition.fields.find(_.name == name).get.tpe
      Slot(name, declared, field, tpe => found => s"Field '$name' has type $tpe, found $found")
    }
    val written = Applied(definition.name, definition.params.map(_ => Int32)).render
    val unsolved = (param: String) =>
      s"Can't tell which type '$param' of '${definition.name}' is. Write the type, such as x: $written = {...}"
    val (checked, types) = solve(definition.name, definition.params, slots, None, unsolved, value.info.source, scope)
    val tpe = types.fold(Kind.Failed)(args => Kind.Known(Applied(definition.name, args)))
    StructLiteral(fields.map(_._1).zip(checked))(using record(value, tpe)) -> tpe

  // ───── type parameters ─────────────────────────────────────────────────────

  /** Whether the type of `value` can still follow the other arguments. */
  private def flexible(value: FlowExpr): Boolean = value match
    case StructLiteral(_)             => true
    case ArrayLiteral(items, None, _) => items.forall(flexible)
    case _                            => literalNumber(value).isDefined

  /** Whether `value` consists only of number literals, also inside brackets. */
  private def numberItems(value: FlowExpr): Boolean = value match
    case ArrayLiteral(items, None, _) => items.forall(numberItems)
    case _                            => literalNumber(value).isDefined

  /** Whether `value` consists only of empty brackets, which show no type. */
  private def empty(value: FlowExpr): Boolean = value match
    case ArrayLiteral(items, None, _) => items.forall(empty)
    case _                            => false

  /** The type of brackets as a list where the declaration has one. */
  private def asLists(declared: FormosaType, found: FormosaType): FormosaType = (declared, found) match
    case (ListOf(a), Array(b, _))    => ListOf(asLists(a, b))
    case (Array(a, _), Array(b, n))  => Array(asLists(a, b), n)
    case _                           => found

  /** Checks values against types with parameters, and finds the type of each parameter.
    *
    * Values that show their own type come first, then the expected type, and then literals. Every value is finally
    * checked against its complete type.
    *
    * @param user
    *   name of the flow or struct with the parameters
    * @param expected
    *   a type with parameters, and what the context needs it to be
    * @param unsolved
    *   message for a parameter that nothing shows
    * @return
    *   the checked values, and the types unless there was a mistake
    */
  private def solve(
      user: String,
      params: List[String],
      slots: List[Slot],
      expected: Option[(FormosaType, FormosaType)],
      unsolved: String => String,
      source: Option[SourceRef],
      scope: Scope
  ): (List[FlowExpr], Option[List[FormosaType]]) =
    val solver = TypeSolver(params)
    val before = errors.size
    var done = Map.empty[Int, (FlowExpr, Kind)]
    val declared = slots.map(s => if kind(s.declared) == Kind.Failed then None else Some(table.resolve(s.declared)))
    val (functions, values) = slots.zipWithIndex.partition((_, i) => declared(i).exists(_.isInstanceOf[Function]))
    val open = values.filter((_, i) => declared(i).exists(FormosaType.params(_).nonEmpty))

    /** Learns from the type of brackets or a literal, or gives the reasons why it has none. The final check looks at
      * its items again.
      */
    def learn(slot: Slot, i: Int, solver: TypeSolver): List[TypeError] =
      val ((_, tpe), problems) = attempt(infer(slot.value, scope))
      tpe match
        case Kind.Known(found) if problems.isEmpty => solver.solve(declared(i).get, asLists(declared(i).get, found))
        case _                                     => ()
      problems

    def look(slot: Slot, i: Int): Unit =
      val problems = learn(slot, i, solver)
      if problems.nonEmpty then
        errors ++= problems
        done = done.updated(i, slot.value -> Kind.Failed)

    val (later, first) = open.partition((slot, _) => flexible(slot.value))
    first.foreach { (slot, i) =>
      // A value whose type is already settled is checked at the end, where it can use that type.
      if solver.isOpen(declared(i).get) then
        if brackets(slot.value) then look(slot, i)
        else
          val (result, tpe) = infer(slot.value, scope)
          done = done.updated(i, result -> tpe)
          tpe match
            case Kind.Known(found) => solver.solve(declared(i).get, found)
            case _                 => ()
    }
    expected.foreach(solver.solve)
    val (plain, structs) = later.filterNot((slot, _) => empty(slot.value)).partition((slot, _) => numberItems(slot.value))
    def waiting(slots: List[(Slot, Int)]) = slots.filter((_, i) => solver.isOpen(declared(i).get))
    // One struct can show what another one leaves out, so only those that stay open have to be complete.
    waiting(structs).foreach((slot, i) => learn(slot, i, solver))
    waiting(structs).foreach(look)
    // Numbers that share a parameter agree on the widest type.
    val suggestions = waiting(plain).map { (slot, i) =>
      val own = TypeSolver(params)
      learn(slot, i, own)
      own
    }
    solver.open.foreach { name =>
      val types = suggestions.flatMap(_.get(name))
      val best = if types.forall(numeric) then types.maxByOption(numbers.indexOf(_)) else types.headOption
      best.foreach(solver.solve(Param(name), _))
    }
    waiting(plain).foreach(look)

    // The types of their inputs are known by now.
    functions.foreach((slot, i) => done = done.updated(i, function(user, slot, solver, scope) -> Kind.Never))

    if errors.size == before then solver.open.headOption.foreach(name => report(unsolved(name), source))
    val checked = slots.zipWithIndex.map { (slot, i) =>
      val known = declared(i).filterNot(solver.isOpen).map(solver(_))
      (done.get(i), known) match
        case (Some((result, tpe)), Some(t)) => compare(slot.value, result, tpe, Want(t, slot.say(t.render)))
        case (Some((result, _)), None)      => result
        case (None, Some(t))                => check(slot.value, Want(t, slot.say(t.render)), scope)
        case (None, None)                   => tolerate(slot.value, scope)
    }
    if errors.size == before then
      params.zip(solver.solution.getOrElse(Nil)).find((_, tpe) => holdsUnit(tpe)).foreach { (name, _) =>
        report(s"'$user' can't use unit as '$name'", source)
      }
    checked -> solver.solution.filter(_ => errors.size == before)

  /** Checks a function given to a flow, and learns from its result.
    *
    * @param user
    *   name of the flow that takes it
    */
  private def function(user: String, slot: Slot, solver: TypeSolver, scope: Scope): FlowExpr =
    val declared = table.resolve(slot.declared).asInstanceOf[Function]
    val value = slot.value
    val count = declared.inputs.size
    def misfit(found: Int): FlowExpr =
      val needed = if count == 1 then "1 input" else s"$count inputs"
      report(s"'${slot.name}' of '$user' needs a function with $needed, found $found", value.info.source)
      value
    def written(lambda: Lambda): FlowExpr =
      val inputs = declared.inputs.map(solver(_))
      if lambda.params.size != count then misfit(lambda.params.size)
      else if declared.inputs.exists(solver.isOpen) then lambda
      else
        val named = lambda.params.filter(_ != "_")
        named.diff(named.distinct).headOption.foreach { n =>
          report(s"The function for '${slot.name}' uses the name '$n' twice", value.info.source)
        }
        val inner = lambda.params.zip(inputs.map(Kind.Known(_))).filter(_._1 != "_")
        val around = Scope(scope.names ++ inner, None)
        val problems =
          if !solver.isOpen(declared.output) then Nil
          else
            val ((_, tpe), problems) = attempt(infer(lambda.body, around))
            tpe match
              case Kind.Known(found) if problems.isEmpty => solver.solve(declared.output, asLists(declared.output, found))
              case _                                     => ()
            problems
        errors ++= problems
        if problems.nonEmpty || solver.isOpen(declared.output) then lambda
        else
          val output = solver(declared.output)
          val wanted = Want(output, found => s"The function for '${slot.name}' must give ${output.render}, found $found")
          val info = value.info.copy(tpe = Some(Function(inputs, output)))
          Lambda(lambda.params, check(lambda.body, wanted, around))(using info)
    value match
      case lambda: Lambda => written(lambda)
      case Var(name) if functionOf(name, scope).isDefined =>
        val found = functionOf(name, scope).get
        solver.solve(declared, found)
        val known = solver(declared)
        if known != found && !solver.isOpen(declared) then
          report(slot.say(known.render)(found.render), value.info.source)
        Var(name)(using value.info.copy(tpe = Some(found)))
      case Var(name) if !scope.names.contains(name) && table.callable(name).isDefined =>
        val signature = table.callable(name).get
        if signature.inputs.size != count then misfit(signature.inputs.size)
        else
          if signature.params.isEmpty then
            declared.inputs.lazyZip(signature.inputs).foreach((t, port) => solver.solve(t, table.resolve(port.tpe)))
          val params = signature.inputs.indices.map(i => s"in${i + 1}").toList
          given NodeInfo = value.info
          written(Lambda(params, Call(CallId(s"$owner#f:$name"), name, params.map(Var(_)))))
      case _ =>
        infer(value, scope)._2 match
          case Kind.Known(found) => report(slot.say(solver(declared).render)(found.render), value.info.source)
          case _                 => ()
        value

  private def fieldMessage(name: String, tpe: FormosaType): String => String =
    found => s"Field '$name' has type ${table.resolve(tpe).render}, found $found"

  /** The one struct with exactly these fields that accepts the values. */
  private def structLiteral(value: FlowExpr, fields: List[(String, FlowExpr)], scope: Scope): (FlowExpr, Kind) =
    val names = fields.map(_._1).toSet
    val candidates = table.literalStructs.filter(_.fields.map(_.name).toSet == names)
    def fill(definition: StructDef): (FlowExpr, Kind) =
      val named = fields.map(_._1)
      // Repeated fields have the same message for every struct.
      if definition.params.nonEmpty && named.distinct == named then genericValue(value, fields, definition, scope)
      else
        val tpe = Named(definition.name)
        structValue(value, fields, definition, tpe, scope) -> Kind.Known(tpe)
    candidates match
      case Nil =>
        val hint = table.moduleStructs(names).headOption.fold("")(s => s" here. Write the type, such as x: $s = {...}")
        failed(s"No struct has exactly the fields ${fields.map(_._1).mkString(", ")}$hint", value)
      case List(only) => fill(only)
      case many =>
        val attempts = many.map(definition => definition -> attempt(fill(definition)))
        attempts.collect { case (definition, (result, Nil)) => definition -> result } match
          case List((_, result)) => result
          case Nil                        =>
            // An error that every struct gives has nothing to do with the choice.
            val shared = attempts.map(_._2._2).reduce((a, b) => a.filter(b.contains))
            if shared.nonEmpty then
              errors ++= shared
              value -> Kind.Failed
            else failed(s"These values fit none of the structs ${many.map(_.name).mkString(", ")}", value)
          case several =>
            val fitting = several.map(_._1.name)
            failed(
              s"This value fits several structs: ${fitting.mkString(", ")}. " +
                s"Write the type, such as x: ${fitting.head} = {...}",
              value
            )

  private def updating(update: StructUpdate, scope: Scope): (FlowExpr, Kind) =
    val StructUpdate(base, fields, source, _) = update
    val (target, tpe) = infer(base, scope)
    def give(checked: List[(String, FlowExpr)], struct: Option[StructDef], result: Kind) =
      StructUpdate(target, checked, source, struct)(using record(update, result)) -> result
    def unknown = fields.map((name, field) => name -> tolerate(field, scope))
    tpe match
      case Kind.Known(struct) if table.struct(struct).isDefined =>
        val definition = table.struct(struct).get
        val names = fields.map(_._1)
        names.diff(names.distinct).distinct.foreach { n =>
          report(s"Field '$n' is updated more than once", update.info.source)
        }
        val checked = fields.map { (name, field) =>
          name -> (definition.fields.find(_.name == name) match
            case Some(f) => checkDeclared(field, f.tpe, fieldMessage(name, f.tpe), scope)
            case None =>
              report(s"Struct '${definition.name}' has no field '$name'", field.info.source.orElse(update.info.source))
              tolerate(field, scope)
          )
        }
        give(checked, Some(definition), tpe)
      case Kind.Known(other) =>
        val message = s"'with' updates a struct, found ${other.render}"
        report(opaque(other, "it has no fields").getOrElse(message), update.info.source)
        give(unknown, None, Kind.Failed)
      case _ => give(unknown, None, Kind.Failed)

  private def fieldOf(field: Field, scope: Scope): (FlowExpr, Kind) =
    val Field(base, name) = field
    base match
      case Var(id) if !scope.names.contains(id) && table.domain(id).isDefined =>
        val domain = table.domain(id).get
        if !domain.variants.contains(name) then failed(s"Unknown variant '$id.$name'", field)
        else
          val tpe = Kind.Known(domain)
          Literal(FlowLiteral.Variant(domain, name))(using record(field, tpe)) -> tpe
      case _ =>
        val (target, tpe) = infer(base, scope)
        def missing(message: String): Kind =
          report(message + localInstead(base, scope), field.info.source)
          Kind.Failed
        val result = tpe match
          case Kind.Known(_: (ListOf | Array)) if name == "length" => Kind.Known(Int32)
          case Kind.Known(list: ListOf) =>
            missing(s"${list.render} has no field '$name'. Use length, or call a list function")
          case Kind.Known(_: Finite) => missing(s"An enum has no field '$name'")
          case Kind.Known(struct) if table.struct(struct).isDefined =>
            table.struct(struct).get.fields.find(_.name == name) match
              case Some(f) => kind(f.tpe)
              case None    => missing(s"Struct '${struct.render}' has no field '$name'")
          case Kind.Known(other) =>
            missing(opaque(other, s"it has no field '$name'").getOrElse(s"${other.render} has no field '$name'"))
          case other             => other
        Field(target, name)(using record(field, result)) -> result

  /** Explains why `strings.length` doesn't mean the module. */
  private def localInstead(base: FlowExpr, scope: Scope): String = base match
    case Var(name) if scope.names.contains(name) && table.isModule(name) =>
      s". '$name' is a local value here, not the module. Rename it to use the module"
    case _ => ""

  // ───── list functions ──────────────────────────────────────────────────────

  private def method(call: Method, want: Option[Want], scope: Scope): (FlowExpr, Kind) =
    val Method(base, name, args, source, _) = call
    def give(target: FlowExpr, resolved: List[FlowExpr], tpe: Kind): (FlowExpr, Kind) =
      val result = tpe match
        case Kind.Known(t) => Some(t)
        case _             => None
      Method(target, name, resolved, source, result)(using record(call, tpe)) -> tpe

    /** Checks the parameters of a function and returns the scope of its body. */
    def function(arg: FlowExpr, params: List[Kind]): Option[(Lambda, Scope)] =
      val sample = if params.size == 1 then "x => ..." else "(total, x) => ..."
      arg match
        case lambda @ Lambda(names, _) if names.size == params.size =>
          val named = names.filter(_ != "_")
          named.diff(named.distinct).headOption.foreach { n =>
            report(s"'$name' uses the name '$n' twice", arg.info.source)
          }
          val inner = names.zip(params).filter(_._1 != "_")
          Some(lambda -> Scope(scope.names ++ inner, None))
        case _ =>
          report(s"'$name' needs a function such as '$sample'", arg.info.source.orElse(call.info.source))
          None

    def body(lambda: Lambda, value: FlowExpr): FlowExpr = Lambda(lambda.params, value)(using lambda.info)

    if !listFunctions.contains(name) then
      base match
        case Var(id) if !scope.names.contains(id) => failed(s"Unknown name or module '$id'", call)
        case _ =>
          val known = s"Lists have length, ${listFunctions.mkString(", ")}"
          failed(s"Unknown list function '$name'. $known${localInstead(base, scope)}", call)
    else
      val (inferred, tpe) = infer(base, scope)
      val (target, element) = (inferred, tpe) match
        case (_, Kind.Known(ListOf(t))) => inferred -> Kind.Known(t)
        case (ArrayLiteral(items, None, at), Kind.Known(Array(t, _))) =>
          ArrayLiteral(items, Some(t), at)(using inferred.info.copy(tpe = Some(ListOf(t)))) -> Kind.Known(t)
        case (_, Kind.Known(other)) =>
          val message = s"'$name' needs a list, found ${other.render}"
          report(opaque(other, "it isn't a list").getOrElse(message), call.info.source)
          inferred -> Kind.Failed
        case _ => inferred -> Kind.Failed
      val same = element match
        case Kind.Known(t) => Kind.Known(ListOf(t))
        case _             => Kind.Failed
      (name, args) match
        case ("map", List(f)) =>
          function(f, List(element)).fold(give(target, args, Kind.Failed)) { (lambda, inner) =>
            val wanted = want.map(_.tpe).collect { case list @ ListOf(t) =>
              Want(t, found => s"A ${list.render} can't hold $found")
            }
            val (value, result) = wanted match
              case Some(item) => check(lambda.body, item, inner) -> Kind.Known(item.tpe)
              case None       => infer(lambda.body, inner)
            val list = result match
              case Kind.Known(FormosaType.Unit) =>
                report("The function in 'map' gives no value. Use 'for' to run steps", lambda.body.info.source)
                Kind.Failed
              case Kind.Known(t) => Kind.Known(ListOf(t))
              case _             => Kind.Failed
            give(target, List(body(lambda, value)), list)
          }
        case ("filter", List(f)) =>
          function(f, List(element)).fold(give(target, args, Kind.Failed)) { (lambda, inner) =>
            val wanted = Want(Bool, found => s"The function in 'filter' must give bool, found $found")
            give(target, List(body(lambda, check(lambda.body, wanted, inner))), same)
          }
        case ("sortBy", List(f)) =>
          function(f, List(element)).fold(give(target, args, Kind.Failed)) { (lambda, inner) =>
            val (key, found) = infer(lambda.body, inner)
            found match
              case Kind.Known(t) if !table.supports(t, Use.SortKey) =>
                val message = s"The function in 'sortBy' must give a number or string, found ${t.render}"
                report(message, lambda.body.info.source.orElse(call.info.source))
              case _ => ()
            give(target, List(body(lambda, key)), same)
          }
        case ("fold", List(start, f)) =>
          val (initial, first) = want match
            case Some(wanted) => check(start, wanted, scope) -> Kind.Known(wanted.tpe)
            case None         => infer(start, scope)
          if first == Kind.Known(FormosaType.Unit) then
            report("'fold' needs a first value, but this gives none", start.info.source.orElse(call.info.source))
          function(f, List(first, element)).fold(give(target, args, Kind.Failed)) { (lambda, inner) =>
            val before = errors.size
            val value = first match
              case Kind.Known(total) =>
                val say = (found: String) => s"'fold' starts with ${total.render}, but its function gives $found"
                check(lambda.body, Want(total, say), inner)
              case _ => tolerate(lambda.body, inner)
            // After a mistake in the function, the start value may be the part that is wrong.
            give(target, List(initial, body(lambda, value)), if errors.size == before then first else Kind.Failed)
          }
        case ("take" | "drop", List(count)) =>
          val wanted = Want(Int32, found => s"'$name' needs an int, found $found")
          give(target, List(check(count, wanted, scope)), same)
        case _ =>
          val needed = if name == "fold" then "a first value and a function" else "one argument"
          report(s"'$name' needs $needed, found ${args.size} argument(s)", call.info.source)
          give(target, args, Kind.Failed)

  // ───── match and loop ──────────────────────────────────────────────────────

  private def matching(value: Match, want: Option[Want], scope: Scope): (FlowExpr, Kind) =
    val Match(base, arms, fallback, unit) = value
    val (target, tpe) = infer(base, scope)
    val patterns = tpe match
      case Kind.Known(domain: Finite) => variants(domain, arms, fallback.isDefined, value)
      case Kind.Known(known)          => literals(known, arms, fallback.isDefined, value)
      case _                          => arms.map(_.pattern)

    val bodies = arms.map(_.body) ++ fallback
    val branches =
      if unit then Some(Want(FormosaType.Unit, found => s"Statement-form match branches must be unit, found $found"))
      else want
    val (checked, result) = branches match
      case Some(wanted) => bodies.map(check(_, wanted, scope)) -> Kind.Known(wanted.tpe)
      case None         => agree(bodies, scope, (a, b) => s"Match branches must agree, found $a and $b")
    val (resolved, other) = checked.splitAt(arms.size)
    val pattern = record(target, tpe).tpe
    val cases = arms.lazyZip(patterns).lazyZip(resolved).map { (arm, p, body) =>
      MatchArm(p, body)(using arm.info.copy(tpe = pattern))
    }
    Match(target, cases.toList, other.headOption, unit)(using record(value, result)) -> result

  /** Every variant appears exactly once, unless the match came from `in {A, B}`. */
  private def variants(
      domain: Finite,
      arms: List[MatchArm],
      hasDefault: Boolean,
      value: Match
  ): List[FlowLiteral] =
    val named = arms.map(_.pattern).collect { case p: FlowLiteral.Pattern => p }
    val membership = named.headOption.exists(_.membership)
    val source = named.headOption.flatMap(_.source).orElse(value.info.source)
    val names = named.map(_.name)
    val missing = domain.variants.diff(names)
    def at(name: String) = arms(names.lastIndexOf(name)).info.source.orElse(source)
    val problem =
      if !membership && hasDefault then Some(s"Enum match on $domain cannot use default" -> source)
      else if named.size != arms.size then
        val other = arms.find(!_.pattern.isInstanceOf[FlowLiteral.Pattern])
        Some(s"Expected a variant of $domain" -> other.flatMap(_.info.source).orElse(source))
      else
        names
          .find(!domain.variants.contains(_))
          .map(n => s"Unknown variant '$domain.$n'" -> at(n))
          .orElse(names.diff(names.distinct).headOption.map(n => s"Duplicate variant '$domain.$n'" -> at(n)))
          .orElse(Option.when(!membership && missing.nonEmpty) {
            s"Non-exhaustive match on $domain. Missing cases: ${missing.mkString(", ")}" -> source
          })
    problem match
      case Some((message, line)) =>
        report(message, line)
        arms.map(_.pattern)
      case None => names.map(FlowLiteral.Variant(domain, _))

  private def literals(tpe: FormosaType, arms: List[MatchArm], hasDefault: Boolean, value: Match): List[FlowLiteral] =
    if arms.exists(_.pattern.isInstanceOf[FlowLiteral.Pattern]) then
      report("Named cases and membership require an enum operand", value.info.source)
    else if !matchable(tpe) then
      val message = s"Match supports only int, long, double, bool, string and enum values, found ${tpe.render}"
      report(opaque(tpe, "'match' has no cases for it").getOrElse(message), value.info.source)
    else
      arms.filterNot(arm => accepts(tpe, arm.pattern)).foreach { arm =>
        val found = literalType(arm.pattern).render
        report(s"This case is ${article(found)}, but the matched value is ${tpe.render}", arm.info.source)
      }
      if !hasDefault then report("Value-producing match expressions must define a default branch", value.info.source)
    arms.map(_.pattern)

  private def article(tpe: String): String = if tpe == "int" then "an int" else s"a $tpe"

  private def looping(loop: Loop, want: Option[Want], scope: Scope): (FlowExpr, Kind) =
    var names = scope.names
    // A start value can use the bindings before it.
    val bindings = loop.bindings.map { case LoopBinding(name, start, declared) =>
      val written = declared.map(table.resolve)
      val (initial, tpe) = bound(name, start, written, Scope(names, scope.recur), start.info.source)
      names = names.updated(name, tpe)
      LoopBinding(name, initial, written) -> (name -> tpe)
    }
    val (stmts, inner) = statements(loop.body.statements, Scope(names, Some(bindings.map(_._2))), None)
    val (result, tpe) = want match
      case Some(wanted) => check(loop.body.result, wanted, inner) -> Kind.Known(wanted.tpe)
      case None         => infer(loop.body.result, inner)
    if tpe == Kind.Never || !yields(loop.body.result) then
      report("A loop needs a 'yield' to give a value", loop.info.source)
    Loop(bindings.map(_._1), LoopBody(stmts, result))(using record(loop, tpe)) -> tpe

  /** FlowSemanticChecker reports a body that ends in anything else. */
  private def yields(tail: FlowExpr): Boolean = tail match
    case Recur(_)               => false
    case IfThenElse(_, yes, no) => yields(yes) || yields(no)
    case Do(region)             => yields(region.result)
    case _                      => true

  /** Checks the value of a new name. After a mistake its type is unknown, because uses would repeat the error. */
  private def known(body: FlowExpr, want: Want, scope: Scope): (FlowExpr, Kind) =
    val before = errors.size
    val checked = check(body, want, scope)
    checked -> (if errors.size == before then Kind.Known(want.tpe) else Kind.Failed)

  private def bound(
      name: String,
      body: FlowExpr,
      written: Option[FormosaType],
      scope: Scope,
      source: Option[SourceRef]
  ): (FlowExpr, Kind) =
    def invalid(message: String): (FlowExpr, Kind) =
      report(message, source)
      tolerate(body, scope) -> Kind.Failed
    (written, body) match
      case (Some(tpe), _) =>
        table.undeclared(tpe) match
          case Some(id)               => invalid(s"Unknown type '$id'")
          case None if !table.complete(tpe) => tolerate(body, scope) -> Kind.Failed
          case None if holdsUnit(tpe) => invalid(s"'$name' can't have the type ${tpe.render}")
          case None => known(body, Want(tpe, found => s"'$name' has type ${tpe.render}, found $found"), scope)
      case (None, ArrayLiteral(Nil, None, _)) =>
        failed(s"Write the type of the empty list '$name', such as list<int>[]", body)
      case _ => value(name, infer(body, scope), body)

  /** Rejects a result that can't be bound to a name. */
  private def value(name: String, typed: (FlowExpr, Kind), at: FlowExpr): (FlowExpr, Kind) = typed match
    case (_, Kind.Known(FormosaType.Unit)) => failed(s"'$name' needs a value, but this gives none", at)
    case (result, Kind.Never)              => result -> Kind.Failed
    case other                             => other

  // ───── statements ──────────────────────────────────────────────────────────

  /** Checks statements in order.
    *
    * @param result
    *   name and type of the value that the statements produce. Its last binding must have this type. An earlier one is
    *   a separate value, but a literal still follows the result.
    */
  private def statements(
      stmts: List[FlowStmt],
      start: Scope,
      result: Option[(String, Want)]
  ): (List[FlowStmt], Scope) =
    val last = stmts.lastIndexWhere {
      case FlowStmt.Let(FlowBinding(name, _, _)) => result.exists(_._1 == name)
      case _                                     => false
    }
    var scope = start
    val checked = stmts.zipWithIndex.map { (stmt, i) =>
      val want = stmt match
        case FlowStmt.Let(FlowBinding(name, body, declared)) =>
          result.collect {
            case (id, wanted) if id == name && (i == last || (declared.isEmpty && fits(body, wanted.tpe))) => wanted
          }
        case _ => None
      val (done, next) = statement(stmt, scope, want)
      scope = next
      done
    }
    checked -> scope

  private def statement(stmt: FlowStmt, scope: Scope, want: Option[Want]): (FlowStmt, Scope) =
    given NodeInfo = stmt.info
    stmt match
      case FlowStmt.Discard(body) => FlowStmt.Discard(infer(body, scope)._1) -> scope
      case FlowStmt.Let(FlowBinding(name, body, declared)) =>
        val written = declared.map(table.resolve)
        val (result, tpe) = (want, written) match
          case (Some(wanted), Some(t)) if wanted.tpe != t && kind(t) != Kind.Failed =>
            report(wanted.say(t.render) + hint(t, wanted.tpe), stmt.info.source)
            body -> Kind.Failed
          case (Some(wanted), Some(t)) if wanted.tpe == t => known(body, wanted, scope)
          case (Some(wanted), None)                       => known(body, wanted, scope)
          case _                                          => bound(name, body, written, scope, stmt.info.source)
        FlowStmt.Let(FlowBinding(name, result, written)) -> scope.bind(name, tpe)
      case FlowStmt.Assign(name, body, source) =>
        val result = scope.names.get(name) match
          case Some(Kind.Known(tpe)) =>
            check(body, Want(tpe, found => s"Variable '$name' has type ${tpe.render}, found $found"), scope)
          case _ => tolerate(body, scope)
        FlowStmt.Assign(name, result, source) -> scope
      case FlowStmt.Branch(names, cond, yes, no) =>
        val test = condition(cond, "An 'if' condition", scope)
        FlowStmt.Branch(names, test, block(yes, scope), block(no, scope)) -> scope
      case FlowStmt.Repeat(names, cond, body) =>
        FlowStmt.Repeat(names, condition(cond, "A 'while' condition", scope), block(body, scope)) -> scope
      case FlowStmt.For(name, over, names, body, source, _) =>
        val (values, item) = over match
          case LoopSource.Items(items) =>
            val (list, tpe) = infer(items, scope)
            val element = tpe match
              case Kind.Known(ListOf(t))   => Kind.Known(t)
              case Kind.Known(Array(t, _)) => Kind.Known(t)
              case Kind.Known(other) =>
                val message = s"'for' needs a range such as 0..10, a list or an array, found ${other.render}"
                report(
                  opaque(other, "it has no items").getOrElse(message),
                  items.info.source.orElse(stmt.info.source)
                )
                Kind.Failed
              case other => other
            LoopSource.Items(list) -> element
          case LoopSource.Range(low, high) =>
            val say = (a: String, b: String) => s"Both bounds of a 'for' range must have the same type, found $a and $b"
            val (List(first, end), tpe) = agree(List(low, high), scope, say): @unchecked
            val counter = tpe match
              case Kind.Known(t) if t != Int32 && t != Int64 =>
                report(s"A 'for' range needs int or long bounds, found ${t.render}", stmt.info.source)
                Kind.Failed
              case other => other
            LoopSource.Range(first, end) -> counter
        val inner = if name == "_" then scope else scope.bind(name, item)
        val tpe = item match
          case Kind.Known(t) => Some(t)
          case _             => None
        FlowStmt.For(name, values, names, block(body, inner), source, tpe) -> scope

  private def block(source: FlowBlock, scope: Scope): FlowBlock =
    val (stmts, inner) = statements(source.statements, scope, None)
    // Lowering adds the new values of outer variables, so these names always exist.
    val values = source.values.map {
      case value @ Var(name) => Var(name)(using record(value, inner.names.getOrElse(name, Kind.Failed)))
      case other             => infer(other, inner)._1
    }
    FlowBlock(stmts, values)

object TypeChecker:
  /** Result of inference. `Never` is the type of `recur`, which matches any other branch. `Failed` marks an expression
    * that already has an error, so that one mistake gives one message.
    */
  private[types] enum Kind derives CanEqual:
    case Known(tpe: FormosaType)
    case Never
    case Failed

  /** Type that the context expects, and the message for a value of another type. */
  private[types] final case class Want(tpe: FormosaType, say: String => String)

  /** Value for a declared type that can contain type parameters. `say` takes the complete type and the found one. */
  private final case class Slot(name: String, declared: FormosaType, value: FlowExpr, say: String => String => String)

  /** Names in scope, and the bindings of the enclosing loop. */
  private[types] final case class Scope(names: Map[String, Kind], recur: Option[List[(String, Kind)]] = None):
    def bind(name: String, tpe: Kind): Scope = copy(names = names.updated(name, tpe))

  private[lang] val listFunctions: List[String] = List("map", "filter", "fold", "sortBy", "take", "drop")

  private def matchable(tpe: FormosaType): Boolean =
    tpe == Int32 || tpe == Int64 || tpe == Float64 || tpe == Bool || tpe == FormosaType.String

  private def operatorOf(op: TestCompareOp): FlowOperator = op match
    case TestCompareOp.Eq  => FlowOperator.Eq
    case TestCompareOp.Neq => FlowOperator.Ne
    case TestCompareOp.Lt  => FlowOperator.Lt
    case TestCompareOp.Lte => FlowOperator.Le
    case TestCompareOp.Gt  => FlowOperator.Gt
    case TestCompareOp.Gte => FlowOperator.Ge
