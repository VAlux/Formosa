package lang

import lang.model.flow.Flow.{FlowBinding, FlowRegion, MatchArm, OrderedBinding, OrderedLoopBinding, OrderedRegion, LoopBinding}
import lang.model.flow.{Flow, FlowBlock, FlowExpr, FlowLiteral, FlowOperator, FlowStmt, LoopSource, OrderedFlow}
import lang.model.{FormosaType, OrderedAtom, OrderedBlock, OrderedStmt, OrderedValue, Port}

import scala.collection.mutable

/** Normalizes source-level flows into the compiler's ordered IR.
  *
  * The normalizer is deliberately separate from parsing: parsing preserves user-written structure, while this pass
  * makes evaluation order explicit, hoists nested calls into ANF-style temporary bindings, and renames region-local
  * bindings to keep lexical scopes unambiguous for code generation.
  */
object FlowNormalizer:

  /** Converts a source [[Flow]] into an [[OrderedFlow]].
    *
    * The resulting IR preserves source order and call-site identity, lowers `do` regions into ordered statements, keeps
    * `if`/`loop` as structured values, and ensures nested call expressions only appear behind ordered temporaries.
    */
  def normalize(flow: Flow): Result[OrderedFlow] =
    normalize(flow, None)

  def normalize(flow: Flow, source: Option[SourceRef]): Result[OrderedFlow] =
    try Right(normalizeUnsafe(flow)._1)
    catch
      case error: RuntimeException =>
        Left(DiagnosticReport.one(Diagnostic(DiagnosticDomain.normalizing, error.getMessage, source)))

  /** Normalizes one statement of a test body. Also returns the new name of every variable that the statement binds or
    * updates, so that the statements and assertions after it read the current value. Its nested bindings are all read.
    */
  def normalizeTestStatement(stmt: FlowStmt): (List[OrderedStmt], Map[String, String]) =
    val (flow, scope) = normalizeUnsafe(Flow("__test", Nil, Port("_", FormosaType.Unit), List(stmt)))
    val visible = flow.statements.collect { case OrderedStmt.Let(OrderedBinding(name, _)) => name }
    (readUnusedBindings(flow, visible.toSet).statements, scope)

  /** Read every binding at least once, because Go rejects local variables that are never used. */
  def readUnusedBindings(flow: OrderedFlow): OrderedFlow = readUnusedBindings(flow, Set.empty)

  private def readUnusedBindings(flow: OrderedFlow, usedLater: Set[String]): OrderedFlow =
    val used = mutable.Set.from(usedLater + flow.output.name)
    TypeDependencies.visit(flow.statements) { case OrderedAtom.Var(name) => used += name }

    def region(r: OrderedRegion): OrderedRegion = OrderedRegion(statements(r.statements), value(r.result))
    def block(b: OrderedBlock): OrderedBlock = b.copy(statements = statements(b.statements))
    def value(v: OrderedValue): OrderedValue = v match
      case OrderedValue.Condition(cond, yes, no, unit) => OrderedValue.Condition(cond, region(yes), region(no), unit)
      case OrderedValue.Loop(bindings, body)           => OrderedValue.Loop(bindings, region(body))
      case OrderedValue.Yield(inner)                   => OrderedValue.Yield(value(inner))
      case other                                       => other
    def statements(stmts: List[OrderedStmt]): List[OrderedStmt] = stmts.flatMap {
      case OrderedStmt.Let(binding @ OrderedBinding(name, v)) =>
        given FormosaType = binding.tpe
        val let = OrderedStmt.Let(OrderedBinding(name, value(v)))
        if used(name) then List(let) else List(let, OrderedStmt.Discard(OrderedValue.Atom(OrderedAtom.Var(name))))
      case stmt @ OrderedStmt.Discard(v) => List(OrderedStmt.Discard(value(v))(using stmt.tpe))
      case stmt @ OrderedStmt.Branch(names, cond, yes, no) =>
        List(OrderedStmt.Branch(names, cond, block(yes), block(no))(using stmt.types))
      case OrderedStmt.Repeat(bindings, test, cond, b) => List(OrderedStmt.Repeat(bindings, statements(test), cond, block(b)))
    }
    flow.copy(statements = statements(flow.statements))

  private def typeOf(expr: FlowExpr): FormosaType =
    expr.info.tpe.getOrElse(sys.error(s"Internal error: the type checker gave no type to '$expr'"))

  private def itemType(expr: FlowExpr): FormosaType = typeOf(expr) match
    case FormosaType.ListOf(element)   => element
    case FormosaType.Array(element, _) => element
    case other                         => sys.error(s"Internal error: '${other.render}' has no items")

  private def let(name: String, value: OrderedValue, tpe: FormosaType): OrderedStmt =
    OrderedStmt.Let(OrderedBinding(name, value)(using tpe))

  private def normalizeUnsafe(flow: Flow): (OrderedFlow, Map[String, String]) =
    val reservedNames = mutable.Set.from(flow.inputs.map(_.name))
    flow.statements.foreach {
      case FlowStmt.Let(FlowBinding(name, _, _)) => reservedNames += name
      case _                                  => ()
    }
    reservedNames += flow.output.name

    var nextTempIdx = 0

    def freshTemp(): String =
      var candidate = ""
      var occupied = true
      while occupied do
        nextTempIdx += 1
        candidate = s"__anf$nextTempIdx"
        occupied = reservedNames.contains(candidate)
      reservedNames += candidate
      candidate

    def reserveScopedName(base: String): String =
      if !reservedNames.contains(base) then
        reservedNames += base
        base
      else
        var candidate = ""
        var occupied = true
        while occupied do
          nextTempIdx += 1
          candidate = s"${base}__anf$nextTempIdx"
          occupied = reservedNames.contains(candidate)
        reservedNames += candidate
        candidate

    /** Normalizes an expression that must become an [[OrderedAtom]].
      *
      * Compound value-producing expressions such as calls, `if`, `do`, and `loop` are hoisted into temporaries so the
      * resulting ordered IR stays in ANF-like form.
      */
    def normalizeAtom(expr: FlowExpr, env: Map[String, String]): (List[OrderedStmt], OrderedAtom) = expr match
      case FlowExpr.Var(name) =>
        (Nil, OrderedAtom.Var(env.getOrElse(name, name)))
      case FlowExpr.Literal(value) =>
        (Nil, OrderedAtom.Literal(value))
      case FlowExpr.StructLiteral(fields) =>
        val (prefix, normalizedFields) =
          fields.foldLeft((List.empty[OrderedStmt], List.empty[(String, OrderedAtom)])) {
            case ((stmts, acc), (name, value)) =>
              val (valueStmts, atom) = normalizeAtom(value, env)
              (stmts ++ valueStmts, acc :+ (name -> atom))
          }
        (prefix, OrderedAtom.Struct(normalizedFields, typeOf(expr)))
      case FlowExpr.StructUpdate(base, updates, _, struct) =>
        val definition = struct.getOrElse(sys.error("Cannot determine the struct type of the value before 'with'"))
        val (basePrefix, baseAtom) = normalizeAtom(base, env)
        def reusable(atom: OrderedAtom): Boolean = atom match
          case OrderedAtom.Var(_)           => true
          case OrderedAtom.Field(target, _) => reusable(target)
          case _                            => false
        // Copied fields read the original several times, so evaluate anything else only once.
        val (original, copyPrefix) =
          if reusable(baseAtom) then (baseAtom, Nil)
          else
            val temp = freshTemp()
            (OrderedAtom.Var(temp), List(let(temp, OrderedValue.Atom(baseAtom), typeOf(base))))
        val (updatePrefix, changed) =
          updates.foldLeft((List.empty[OrderedStmt], Map.empty[String, OrderedAtom])) {
            case ((stmts, acc), (name, value)) =>
              val (valueStmts, atom) = normalizeAtom(value, env)
              (stmts ++ valueStmts, acc.updated(name, atom))
          }
        val fields = definition.fields.map { field =>
          val value = changed.get(field.name) match
            case Some(atom) => widened(atom, Some(field.tpe))
            case None       => OrderedAtom.Field(original, field.name)
          field.name -> value
        }
        val tpe = FormosaType.Named(definition.name)
        (basePrefix ++ copyPrefix ++ updatePrefix, OrderedAtom.Struct(fields, tpe))
      case FlowExpr.Field(target, name) =>
        val (prefix, normalizedTarget) = normalizeAtom(target, env)
        (prefix, OrderedAtom.Field(normalizedTarget, name))
      case FlowExpr.ArrayLiteral(items, element, _) =>
        val normalized = items.map(normalizeAtom(_, env))
        (normalized.flatMap(_._1), OrderedAtom.Array(normalized.map((_, atom) => widened(atom, element)), typeOf(expr)))
      case FlowExpr.Method(target, name, args, _, _) => normalizeMethod(target, name, args, typeOf(expr), env)
      case FlowExpr.Index(target, index, source) =>
        val (targetPrefix, normalizedTarget) = normalizeAtom(target, env)
        val (indexPrefix, normalizedIndex) = normalizeAtom(index, env)
        (targetPrefix ++ indexPrefix, OrderedAtom.Index(normalizedTarget, normalizedIndex, source))
      case FlowExpr.Binary(op, left, right, _) =>
        val (leftPrefix, normalizedLeft) = normalizeAtom(left, env)
        val (rightPrefix, normalizedRight) = normalizeAtom(right, env)
        val folded = (normalizedLeft, normalizedRight) match
          case (OrderedAtom.Literal(a), OrderedAtom.Literal(b)) => foldAs(op, a, b, typeOf(expr))
          case _                                                => None
        val atom = folded.fold(OrderedAtom.Binary(op, normalizedLeft, normalizedRight))(OrderedAtom.Literal.apply)
        (leftPrefix ++ rightPrefix, atom)
      case FlowExpr.Negate(arg, _) =>
        val (prefix, normalizedArg) = normalizeAtom(arg, env)
        val folded = normalizedArg match
          case OrderedAtom.Literal(value) => FlowOperator.negate(value)
          case _                          => None
        (prefix, folded.fold(OrderedAtom.Negate(normalizedArg))(OrderedAtom.Literal.apply))
      case FlowExpr.Format(parts, _, types) =>
        if types.size != parts.size then sys.error("Cannot determine the type of a value in f\"...\"")
        val normalized = parts.map(normalizeAtom(_, env))
        val texts = normalized.zip(types).map {
          case ((_, atom), FormosaType.String) => atom
          case ((_, atom), _)                  => OrderedAtom.Text(atom)
        }
        val joined = texts.reduceLeft(OrderedAtom.Binary(FlowOperator.Add, _, _))
        (normalized.flatMap(_._1), joined)
      case FlowExpr.Call(_, _, _) | FlowExpr.Do(_) | FlowExpr.IfThenElse(_, _, _) | FlowExpr.Match(_, _, _, _) |
          FlowExpr.Loop(_, _) =>
        val (prefix, value) = normalizeValue(expr, env)
        val tempName = freshTemp()
        (prefix :+ let(tempName, value, typeOf(expr)), OrderedAtom.Var(tempName))
      case unsupported =>
        sys.error(s"Normalization for expression '$unsupported' is not implemented yet")

    /** Widen numeric literals to the target type where needed. */
    def widened(atom: OrderedAtom, tpe: Option[FormosaType]): OrderedAtom = atom match
      case OrderedAtom.Literal(v) => OrderedAtom.Literal(tpe.flatMap(FlowOperator.widen(v, _)).getOrElse(v))
      case other                  => other

    /** Folds in the type of the result. The literals stay as written where that gives the same value. */
    def foldAs(op: FlowOperator, a: FlowLiteral, b: FlowLiteral, tpe: FormosaType): Option[FlowLiteral] =
      def wide(literal: FlowLiteral) = FlowOperator.widen(literal, tpe).getOrElse(literal)
      val exact = FlowOperator.fold(op, wide(a), wide(b))
      FlowOperator.fold(op, a, b).filter(written => exact.contains(wide(written))).orElse(exact)

    def named(name: String): String = if name == "_" then freshTemp() else reserveScopedName(name)

    def scoped(name: String, target: String, env: Map[String, String]): Map[String, String] =
      if name == "_" then env else env + (name -> target)

    def evaluateOnce(expr: FlowExpr, env: Map[String, String]): (List[OrderedStmt], OrderedAtom) =
      normalizeAtom(expr, env) match
        case literal @ (_, OrderedAtom.Literal(_)) => literal
        case (prefix, atom) =>
          val temp = freshTemp()
          (prefix :+ let(temp, OrderedValue.Atom(atom), typeOf(expr)), OrderedAtom.Var(temp))

    /** Loop that counts from `first` to `end`. Each iteration replaces the `carried` bindings with the values of `body`. */
    def countLoop(
        counter: String,
        first: OrderedAtom,
        end: OrderedAtom,
        carried: List[OrderedLoopBinding],
        body: OrderedBlock,
        tpe: FormosaType
    ): OrderedStmt =
      val one = if tpe == FormosaType.Int64 then FlowLiteral.Int64(1) else FlowLiteral.Int32(1)
      // The counter stays below the end before this step, so it can't overflow.
      val step = OrderedAtom.Binary(FlowOperator.Add, OrderedAtom.Var(counter), OrderedAtom.Literal(one))
      val test = OrderedAtom.Binary(FlowOperator.Lt, OrderedAtom.Var(counter), end)
      val counting = OrderedLoopBinding(counter, first)(using tpe)
      OrderedStmt.Repeat(carried :+ counting, Nil, test, body.copy(values = body.values :+ step))

    /** Loop over the items of a list or array in the variable `items`. `body` receives the name of the current item. */
    def itemLoop(
        items: OrderedAtom,
        item: String,
        tpe: FormosaType,
        carried: List[OrderedLoopBinding],
        body: OrderedBlock
    ): OrderedStmt =
      val counter = freshTemp()
      val current = OrderedValue.Atom(OrderedAtom.Index(items, OrderedAtom.Var(counter)))
      val statements = let(item, current, tpe) :: body.statements
      val zero = OrderedAtom.Literal(FlowLiteral.Int32(0))
      val length = OrderedAtom.Field(items, "length")
      countLoop(counter, zero, length, carried, body.copy(statements = statements), FormosaType.Int32)

    /** List functions become loops, so later stages need no functions as values. */
    def normalizeMethod(
        target: FlowExpr,
        name: String,
        args: List[FlowExpr],
        result: FormosaType,
        env: Map[String, String]
    ): (List[OrderedStmt], OrderedAtom) =
      def element = result match
        case FormosaType.ListOf(t) => Some(t)
        case _                     => None
      def join(list: String, item: OrderedAtom, tpe: FormosaType = result): OrderedAtom =
        OrderedAtom.Binary(FlowOperator.Add, OrderedAtom.Var(list), OrderedAtom.Array(List(item), tpe))
      (name, args) match
        case ("take" | "drop", List(count)) =>
          val (targetPrefix, items) = normalizeAtom(target, env)
          val (countPrefix, atom) = normalizeAtom(count, env)
          (targetPrefix ++ countPrefix, OrderedAtom.Part(items, atom, keep = name == "take"))
        case ("map" | "filter", List(FlowExpr.Lambda(List(param), body))) =>
          val (prefix, items) = evaluateOnce(target, env)
          val (collected, item) = (freshTemp(), named(param))
          val (statements, value) = normalizeAtom(body, scoped(param, item, env))
          val iteration =
            if name == "map" then OrderedBlock(statements, List(join(collected, widened(value, element))))
            else
              val kept = freshTemp()
              val yes = OrderedBlock(Nil, List(join(collected, OrderedAtom.Var(item))))
              val no = OrderedBlock(Nil, List(OrderedAtom.Var(collected)))
              val choice = OrderedStmt.Branch(List(kept), value, yes, no)(using List(result))
              OrderedBlock(statements :+ choice, List(OrderedAtom.Var(kept)))
          val start = OrderedLoopBinding(collected, OrderedAtom.Array(Nil, result))(using result)
          (prefix :+ itemLoop(items, item, itemType(target), List(start), iteration), OrderedAtom.Var(collected))
        case ("sortBy", List(FlowExpr.Lambda(List(param), body))) =>
          // The function runs once for each item, in list order. The backend only sorts the collected keys.
          val (prefix, items) = evaluateOnce(target, env)
          val (keys, item) = (freshTemp(), named(param))
          val tpe = FormosaType.ListOf(typeOf(body))
          val (statements, key) = normalizeAtom(body, scoped(param, item, env))
          val start = OrderedLoopBinding(keys, OrderedAtom.Array(Nil, tpe))(using tpe)
          val iteration = OrderedBlock(statements, List(join(keys, key, tpe)))
          val loop = itemLoop(items, item, itemType(target), List(start), iteration)
          (prefix :+ loop, OrderedAtom.Sorted(items, OrderedAtom.Var(keys)))
        case ("fold", List(initial, FlowExpr.Lambda(List(total, param), body))) =>
          val (prefix, items) = evaluateOnce(target, env)
          val (initialPrefix, first) = normalizeAtom(initial, env)
          val (carried, item) = (named(total), named(param))
          val scope = scoped(param, item, scoped(total, carried, env))
          val (statements, value) = normalizeAtom(body, scope)
          val start = OrderedLoopBinding(carried, widened(first, Some(result)))(using result)
          val iteration = OrderedBlock(statements, List(widened(value, Some(result))))
          val loop = itemLoop(items, item, itemType(target), List(start), iteration)
          (prefix ++ initialPrefix :+ loop, OrderedAtom.Var(carried))
        case _ => sys.error(s"Unsupported call of list function '$name'")

    def normalizeStatements(
        statements: List[FlowStmt],
        env: Map[String, String],
        renameBindings: Boolean
    ): (List[OrderedStmt], Map[String, String]) =
      statements.foldLeft((List.empty[OrderedStmt], env)) {
        case ((stmts, currentEnv), FlowStmt.Let(FlowBinding(name, expr, _))) =>
          val (valueStmts, value) = normalizeValue(expr, currentEnv)
          val normalizedName =
            if renameBindings then reserveScopedName(name)
            else
              reservedNames += name
              name
          (
            stmts ++ valueStmts :+ let(normalizedName, value, typeOf(expr)),
            currentEnv + (name -> normalizedName)
          )
        case ((stmts, currentEnv), FlowStmt.Assign(name, expr, _)) =>
          val (valueStmts, value) = normalizeValue(expr, currentEnv)
          val updatedName = reserveScopedName(name)
          (
            stmts ++ valueStmts :+ let(updatedName, value, typeOf(expr)),
            currentEnv + (name -> updatedName)
          )
        case ((stmts, currentEnv), FlowStmt.Branch(names, cond, yes, no)) =>
          val (condStmts, condAtom) = normalizeAtom(cond, currentEnv)
          val blocks = (normalizeBlock(yes, currentEnv), normalizeBlock(no, currentEnv))
          val updated = names.map(reserveScopedName)
          val types = yes.values.map(typeOf)
          (
            stmts ++ condStmts :+ OrderedStmt.Branch(updated, condAtom, blocks._1, blocks._2)(using types),
            currentEnv ++ names.zip(updated)
          )
        case ((stmts, currentEnv), FlowStmt.Repeat(names, cond, body)) =>
          val updated = names.map(reserveScopedName)
          val bindings = carriedNames(names, updated, body, currentEnv)
          val loopEnv = currentEnv ++ names.zip(updated)
          val (test, condAtom) = normalizeAtom(cond, loopEnv)
          (stmts :+ OrderedStmt.Repeat(bindings, test, condAtom, normalizeBlock(body, loopEnv)), loopEnv)
        case ((stmts, currentEnv), FlowStmt.For(name, over, names, body, _, tpe)) =>
          val updated = names.map(reserveScopedName)
          val nextEnv = currentEnv ++ names.zip(updated)
          val carried = carriedNames(names, updated, body, currentEnv)
          val (prefix, loop) = over match
            case LoopSource.Items(items) =>
              val (itemStmts, list) = evaluateOnce(items, currentEnv)
              val item = named(name)
              val iteration = normalizeBlock(body, scoped(name, item, nextEnv))
              (itemStmts, itemLoop(list, item, itemType(items), carried, iteration))
            case LoopSource.Range(low, high) =>
              val (lowStmts, first) = evaluateOnce(low, currentEnv)
              val (highStmts, end) = evaluateOnce(high, currentEnv)
              val counter = named(name)
              val iteration = normalizeBlock(body, scoped(name, counter, nextEnv))
              val counting = tpe.getOrElse(FormosaType.Int32)
              val repeat = countLoop(counter, widened(first, tpe), widened(end, tpe), carried, iteration, counting)
              (lowStmts ++ highStmts, repeat)
          (stmts ++ prefix :+ loop, nextEnv)
        case ((stmts, currentEnv), FlowStmt.Discard(expr)) =>
          val (valueStmts, value) = normalizeValue(expr, currentEnv)
          (stmts ++ valueStmts :+ OrderedStmt.Discard(value)(using typeOf(expr)), currentEnv)
      }

    /** Variables that `body` updates. They start with their current value. */
    def carriedNames(
        names: List[String],
        updated: List[String],
        body: FlowBlock,
        env: Map[String, String]
    ): List[OrderedLoopBinding] =
      names.lazyZip(updated).lazyZip(body.values).map { (name, target, value) =>
        OrderedLoopBinding(target, OrderedAtom.Var(env.getOrElse(name, name)))(using typeOf(value))
      }.toList

    def normalizeBlock(block: FlowBlock, env: Map[String, String]): OrderedBlock =
      val (stmts, scope) = normalizeStatements(block.statements, env, renameBindings = true)
      val values = block.values.map(normalizeAtom(_, scope))
      OrderedBlock(stmts ++ values.flatMap(_._1), values.map(_._2))

    def normalizeRegion(region: FlowRegion, env: Map[String, String]): OrderedRegion =
      val (prefix, regionEnv) = normalizeStatements(region.statements, env, renameBindings = true)
      val (resultPrefix, resultValue) = normalizeValue(region.result, regionEnv)
      OrderedRegion(prefix ++ resultPrefix, resultValue)

    def normalizeExprAsRegion(expr: FlowExpr, env: Map[String, String]): OrderedRegion = expr match
      case FlowExpr.Do(region) => normalizeRegion(region, env)
      case other =>
        val (prefix, value) = normalizeValue(other, env)
        OrderedRegion(prefix, value)

    /** Normalizes a source expression into an ordered value plus any leading statements needed to evaluate it. */
    def normalizeValue(expr: FlowExpr, env: Map[String, String]): (List[OrderedStmt], OrderedValue) = expr match
      case FlowExpr.Var(name) =>
        (Nil, OrderedValue.Atom(OrderedAtom.Var(env.getOrElse(name, name))))
      case FlowExpr.Literal(value) =>
        (Nil, OrderedValue.Atom(OrderedAtom.Literal(value)))
      case FlowExpr.StructLiteral(fields) =>
        val (prefix, normalizedFields) =
          fields.foldLeft((List.empty[OrderedStmt], List.empty[(String, OrderedAtom)])) {
            case ((stmts, acc), (name, value)) =>
              val (valueStmts, atom) = normalizeAtom(value, env)
              (stmts ++ valueStmts, acc :+ (name -> atom))
          }
        (prefix, OrderedValue.Atom(OrderedAtom.Struct(normalizedFields, typeOf(expr))))
      case FlowExpr.Field(target, name) =>
        val (prefix, normalizedTarget) = normalizeAtom(target, env)
        (prefix, OrderedValue.Atom(OrderedAtom.Field(normalizedTarget, name)))
      case FlowExpr.Index(target, index, source) =>
        val (targetPrefix, normalizedTarget) = normalizeAtom(target, env)
        val (indexPrefix, normalizedIndex) = normalizeAtom(index, env)
        (targetPrefix ++ indexPrefix, OrderedValue.Atom(OrderedAtom.Index(normalizedTarget, normalizedIndex, source)))
      case _: FlowExpr.Lambda => sys.error("A function can only be given to a list function such as 'map'")
      case _: FlowExpr.Binary | _: FlowExpr.Negate | _: FlowExpr.StructUpdate | _: FlowExpr.Format |
          _: FlowExpr.ArrayLiteral | _: FlowExpr.Method =>
        val (prefix, atom) = normalizeAtom(expr, env)
        (prefix, OrderedValue.Atom(atom))
      case FlowExpr.Call(callId, callee, args) =>
        val (prefix, normalizedArgs) =
          args.foldLeft((List.empty[OrderedStmt], List.empty[OrderedAtom])) { case ((stmts, acc), arg) =>
            val (argStmts, atom) = normalizeAtom(arg, env)
            (stmts ++ argStmts, acc :+ atom)
          }
        (prefix, OrderedValue.Call(callId, callee, normalizedArgs))
      case FlowExpr.Yield(expr) =>
        val (prefix, value) = normalizeValue(expr, env)
        (prefix, OrderedValue.Yield(value))
      case FlowExpr.Recur(args) =>
        val (prefix, normalizedArgs) =
          args.foldLeft((List.empty[OrderedStmt], List.empty[OrderedAtom])) { case ((stmts, acc), arg) =>
            val (argStmts, atom) = normalizeAtom(arg, env)
            (stmts ++ argStmts, acc :+ atom)
          }
        (prefix, OrderedValue.Recur(normalizedArgs))
      case FlowExpr.Do(region) =>
        val orderedRegion = normalizeRegion(region, env)
        (orderedRegion.statements, orderedRegion.result)
      case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
        val (condPrefix, condAtom) = normalizeAtom(cond, env)
        val thenRegion = normalizeExprAsRegion(thenBranch, env)
        val elseRegion = normalizeExprAsRegion(elseBranch, env)
        (condPrefix, OrderedValue.Condition(condAtom, thenRegion, elseRegion, requireUnitResult = false))
      case FlowExpr.Match(scrutinee, cases, defaultBranch, requireUnitResult) =>
        val (scrutineePrefix, scrutineeAtom) = normalizeAtom(scrutinee, env)

        def normalizeMatchAsRegion(remainingCases: List[MatchArm]): OrderedRegion =
          remainingCases match
            case arm :: Nil if defaultBranch.isEmpty && arm.pattern.isInstanceOf[FlowLiteral.Variant] =>
              // Exhaustiveness was checked before normalization.
              normalizeExprAsRegion(arm.body, env)
            case arm :: tail =>
              OrderedRegion(
                Nil,
                OrderedValue.Condition(
                  OrderedAtom.Equal(scrutineeAtom, OrderedAtom.Literal(arm.pattern)),
                  normalizeExprAsRegion(arm.body, env),
                  normalizeMatchAsRegion(tail),
                  requireUnitResult = requireUnitResult
                )
              )
            case Nil =>
              defaultBranch match
                case Some(body) => normalizeExprAsRegion(body, env)
                case None       => sys.error("Value-producing match expressions must define a default branch")

        val region = normalizeMatchAsRegion(cases)
        // A singleton match has no comparisons. Still evaluate its input (including index checks)
        // and consume the result of a hoisted call in generated Go.
        val evaluate = Option.when(cases.size == 1 && defaultBranch.isEmpty)(
          OrderedStmt.Discard(OrderedValue.Atom(scrutineeAtom))(using typeOf(scrutinee))
        )
        (scrutineePrefix ++ evaluate ++ region.statements, region.result)
      case FlowExpr.Loop(bindings, body) =>
        val (prefix, orderedBindings, loopEnv) =
          bindings.foldLeft((List.empty[OrderedStmt], List.empty[OrderedLoopBinding], env)) {
            case ((stmts, acc, currentEnv), LoopBinding(name, initialValue, _)) =>
              val (valueStmts, atom) = normalizeAtom(initialValue, currentEnv)
              val normalizedName = reserveScopedName(name)
              (
                stmts ++ valueStmts,
                acc :+ OrderedLoopBinding(normalizedName, atom)(using typeOf(initialValue)),
                currentEnv + (name -> normalizedName)
              )
          }
        val (bodyStatements, bodyEnv) = normalizeStatements(body.statements, loopEnv, renameBindings = true)
        val bodyResultRegion = normalizeExprAsRegion(body.result, bodyEnv)
        val orderedBody = OrderedRegion(bodyStatements ++ bodyResultRegion.statements, bodyResultRegion.result)
        (prefix, OrderedValue.Loop(orderedBindings, orderedBody))

    val initialEnv = flow.inputs.map(port => port.name -> port.name).toMap
    val (statements, scope) = normalizeStatements(flow.statements, initialEnv, renameBindings = false)

    (OrderedFlow(flow.name, flow.inputs, flow.output, statements), scope)
