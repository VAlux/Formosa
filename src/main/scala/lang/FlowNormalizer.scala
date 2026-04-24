package lang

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
    try Right(normalizeUnsafe(flow))
    catch
      case error: RuntimeException =>
        Left(DiagnosticReport.one(Diagnostic(DiagnosticDomain.normalizing, error.getMessage, source)))

  private def normalizeUnsafe(flow: Flow): OrderedFlow =
    val reservedNames = mutable.Set.from(flow.inputs.map(_.name))
    flow.statements.foreach {
      case FlowStmt.Let(FlowBinding(name, _)) => reservedNames += name
      case FlowStmt.Discard(_)                => ()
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
        (prefix, OrderedAtom.Struct(normalizedFields))
      case FlowExpr.Field(target, name) =>
        val (prefix, normalizedTarget) = normalizeAtom(target, env)
        (prefix, OrderedAtom.Field(normalizedTarget, name))
      case FlowExpr.ArrayLiteral(items) =>
        val (prefix, normalizedItems) =
          items.foldLeft((List.empty[OrderedStmt], List.empty[OrderedAtom])) { case ((stmts, acc), item) =>
            val (itemStmts, atom) = normalizeAtom(item, env)
            (stmts ++ itemStmts, acc :+ atom)
          }
        (prefix, OrderedAtom.Array(normalizedItems))
      case FlowExpr.Index(target, index) =>
        val (targetPrefix, normalizedTarget) = normalizeAtom(target, env)
        val (indexPrefix, normalizedIndex) = normalizeAtom(index, env)
        (targetPrefix ++ indexPrefix, OrderedAtom.Index(normalizedTarget, normalizedIndex))
      case FlowExpr.Call(_, _, _) | FlowExpr.Do(_) | FlowExpr.IfThenElse(_, _, _) | FlowExpr.Match(_, _, _, _) | FlowExpr.Loop(_, _) =>
        val (prefix, value) = normalizeValue(expr, env)
        val tempName = freshTemp()
        (prefix :+ OrderedStmt.Let(OrderedBinding(tempName, value)), OrderedAtom.Var(tempName))
      case unsupported =>
        sys.error(s"Normalization for expression '$unsupported' is not implemented yet")

    def normalizeStatements(
        statements: List[FlowStmt],
        env: Map[String, String],
        renameBindings: Boolean
    ): (List[OrderedStmt], Map[String, String]) =
      statements.foldLeft((List.empty[OrderedStmt], env)) {
        case ((stmts, currentEnv), FlowStmt.Let(FlowBinding(name, expr))) =>
          val (valueStmts, value) = normalizeValue(expr, currentEnv)
          val normalizedName =
            if renameBindings then reserveScopedName(name)
            else
              reservedNames += name
              name
          (
            stmts ++ valueStmts :+ OrderedStmt.Let(OrderedBinding(normalizedName, value)),
            currentEnv + (name -> normalizedName)
          )
        case ((stmts, currentEnv), FlowStmt.Discard(expr)) =>
          val (valueStmts, value) = normalizeValue(expr, currentEnv)
          (stmts ++ valueStmts :+ OrderedStmt.Discard(value), currentEnv)
      }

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
        (prefix, OrderedValue.Atom(OrderedAtom.Struct(normalizedFields)))
      case FlowExpr.Field(target, name) =>
        val (prefix, normalizedTarget) = normalizeAtom(target, env)
        (prefix, OrderedValue.Atom(OrderedAtom.Field(normalizedTarget, name)))
      case FlowExpr.ArrayLiteral(items) =>
        val (prefix, normalizedItems) =
          items.foldLeft((List.empty[OrderedStmt], List.empty[OrderedAtom])) { case ((stmts, acc), item) =>
            val (itemStmts, atom) = normalizeAtom(item, env)
            (stmts ++ itemStmts, acc :+ atom)
          }
        (prefix, OrderedValue.Atom(OrderedAtom.Array(normalizedItems)))
      case FlowExpr.Index(target, index) =>
        val (targetPrefix, normalizedTarget) = normalizeAtom(target, env)
        val (indexPrefix, normalizedIndex) = normalizeAtom(index, env)
        (targetPrefix ++ indexPrefix, OrderedValue.Atom(OrderedAtom.Index(normalizedTarget, normalizedIndex)))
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
        (scrutineePrefix ++ region.statements, region.result)
      case FlowExpr.Loop(bindings, body) =>
        val (prefix, orderedBindings, loopEnv) =
          bindings.foldLeft((List.empty[OrderedStmt], List.empty[OrderedLoopBinding], env)) {
            case ((stmts, acc, currentEnv), LoopBinding(name, initialValue)) =>
              val (valueStmts, atom) = normalizeAtom(initialValue, currentEnv)
              val normalizedName = reserveScopedName(name)
              (
                stmts ++ valueStmts,
                acc :+ OrderedLoopBinding(normalizedName, atom),
                currentEnv + (name -> normalizedName)
              )
          }
        val (bodyStatements, bodyEnv) = normalizeStatements(body.statements, loopEnv, renameBindings = true)
        val bodyResultRegion = normalizeExprAsRegion(body.result, bodyEnv)
        val orderedBody = OrderedRegion(bodyStatements ++ bodyResultRegion.statements, bodyResultRegion.result)
        (prefix, OrderedValue.Loop(orderedBindings, orderedBody))

    val initialEnv = flow.inputs.map(port => port.name -> port.name).toMap
    val (statements, _) = normalizeStatements(flow.statements, initialEnv, renameBindings = false)

    OrderedFlow(flow.name, flow.inputs, flow.output, statements)

  /** Lowers the ordered straight-line subset to the legacy wire representation.
    *
    * This compatibility path intentionally rejects structured control-flow values such as `if` and `loop`; production
    * structured code generation consumes [[OrderedFlow]] directly.
    */
  def lower(
      flow: OrderedFlow,
      blockDefs: Map[String, BlockDef],
      flowDefs: Map[String, OrderedFlow]
  ): Result[NormalizedFlow] =
    lower(flow, blockDefs, flowDefs, None)

  def lower(
      flow: OrderedFlow,
      blockDefs: Map[String, BlockDef],
      flowDefs: Map[String, OrderedFlow],
      source: Option[SourceRef]
  ): Result[NormalizedFlow] =
    try Right(lowerUnsafe(flow, blockDefs, flowDefs))
    catch
      case error: RuntimeException =>
        Left(DiagnosticReport.one(Diagnostic(DiagnosticDomain.normalizing, error.getMessage, source)))

  private def lowerUnsafe(
      flow: OrderedFlow,
      blockDefs: Map[String, BlockDef],
      flowDefs: Map[String, OrderedFlow]
  ): NormalizedFlow =
    val varToEndpoint = collection.mutable.Map[String, Endpoint]()
    flow.inputs.foreach(p => varToEndpoint(p.name) = Endpoint.In(p.name))

    val wires = collection.mutable.ListBuffer[Wire]()

    def lowerAtom(atom: OrderedAtom): Endpoint = atom match
      case OrderedAtom.Var(name) =>
        varToEndpoint.getOrElse(name, sys.error(s"Undefined variable '$name' in flow '${flow.name}'"))
      case OrderedAtom.Literal(value) =>
        Endpoint.Const(value)
      case OrderedAtom.Equal(_, _) =>
        sys.error(s"Flow '${flow.name}' uses match expressions which are not yet supported by compatibility lowering")
      case OrderedAtom.Struct(fields) =>
        Endpoint.Struct(fields.map { case (name, value) => name -> lowerAtom(value) })
      case OrderedAtom.Field(target, name) =>
        Endpoint.Field(lowerAtom(target), name)
      case OrderedAtom.Array(items) =>
        Endpoint.Array(items.map(lowerAtom))
      case OrderedAtom.Index(target, index) =>
        Endpoint.Index(lowerAtom(target), lowerAtom(index))

    def lowerValue(value: OrderedValue): Endpoint = value match
      case OrderedValue.Atom(atom) =>
        lowerAtom(atom)
      case OrderedValue.Call(callId, calleeName, args) =>
        if calleeName.equalsIgnoreCase("Main") then sys.error(s"Flow 'Main' cannot be called from flow '${flow.name}'")

        val (calleeInputs, calleeOutputName, isUnitCallee) = blockDefs.get(calleeName) match
          case Some(blockDef) =>
            (blockDef.inputs, blockDef.output.name, blockDef.output.tpe == FormosaType.Unit)
          case None =>
            flowDefs.get(calleeName) match
              case Some(subFlow) => (subFlow.inputs, subFlow.output.name, subFlow.output.tpe == FormosaType.Unit)
              case None          => sys.error(s"Unknown block or flow '$calleeName' referenced in flow '${flow.name}'")

        args.zipWithIndex.foreach { case (argAtom, i) =>
          val portName = calleeInputs
            .lift(i)
            .map(_.name)
            .getOrElse(sys.error(s"'$calleeName' has no input at position $i (in flow '${flow.name}')"))
          wires += Wire(lowerAtom(argAtom), Endpoint.Block(calleeName, portName, Some(callId)))
        }

        if calleeInputs.isEmpty && isUnitCallee then
          wires += Wire(Endpoint.In("_"), Endpoint.Block(calleeName, "_", Some(callId)))

        if isUnitCallee then Endpoint.Const(FlowLiteral.Unit)
        else Endpoint.Block(calleeName, calleeOutputName, Some(callId))
      case OrderedValue.Condition(_, _, _, _) =>
        sys.error(s"Flow '${flow.name}' uses if expressions which are not yet supported by compatibility lowering")
      case OrderedValue.Yield(_) | OrderedValue.Recur(_) | OrderedValue.Loop(_, _) =>
        sys.error(s"Flow '${flow.name}' uses loop expressions which are not yet supported by compatibility lowering")

    flow.statements.foreach {
      case OrderedStmt.Let(OrderedBinding(name, value)) =>
        val endpoint = lowerValue(value)
        if name != "_" then varToEndpoint(name) = endpoint
      case OrderedStmt.Discard(value) =>
        lowerValue(value)
    }

    if flow.output.tpe != FormosaType.Unit then
      val outSource = varToEndpoint.getOrElse(
        flow.output.name,
        sys.error(s"Output variable '${flow.output.name}' is never assigned in flow '${flow.name}'")
      )
      wires += Wire(outSource, Endpoint.Out(flow.output.name))

    NormalizedFlow(flow.name, flow.inputs, flow.output, wires.toList)
