package lang.parser

import lang.model.EffectSet
import lang.model.flow.Flow.{FlowRegion, LoopBody}
import lang.model.flow.{FlowExpr, FlowStmt}

/** Computes the union of [[EffectSet]]s reachable from a flow expression or statement.
  *
  * Effects originate from three sources:
  *   - The `inferredEffects` of a referenced block.
  *   - The declared `@effects` of a referenced builtin.
  *   - The previously-inferred effects of a flow that comes earlier in declaration order
  *     (passed in via `visibleFlowEffects`).
  *
  * Unknown callees contribute the empty set — they will be reported separately by [[FlowSemanticChecker]].
  */
private[parser] final class EffectInferencer(
    blockEffects: Map[String, EffectSet],
    builtinEffects: Map[String, EffectSet],
    visibleFlowEffects: Map[String, EffectSet]
):

  private def inferExpr(expr: FlowExpr): EffectSet = expr match
    case FlowExpr.Var(_) | FlowExpr.Literal(_) => EffectSet.empty
    case FlowExpr.StructLiteral(fields) =>
      fields.foldLeft(EffectSet.empty)((acc, kv) => acc ++ inferExpr(kv._2))
    case FlowExpr.StructUpdate(base, fields, _, _) =>
      fields.foldLeft(inferExpr(base))((acc, kv) => acc ++ inferExpr(kv._2))
    case FlowExpr.ArrayLiteral(items, _, _) =>
      items.foldLeft(EffectSet.empty)((acc, item) => acc ++ inferExpr(item))
    case FlowExpr.Method(target, _, args, _, _) =>
      args.foldLeft(inferExpr(target))((acc, arg) => acc ++ inferExpr(arg))
    case FlowExpr.Lambda(_, body) => inferExpr(body)
    case FlowExpr.Field(target, _)     => inferExpr(target)
    case FlowExpr.Index(target, index, _) => inferExpr(target) ++ inferExpr(index)
    case FlowExpr.Binary(_, left, right, _) => inferExpr(left) ++ inferExpr(right)
    case FlowExpr.Negate(arg, _)            => inferExpr(arg)
    case FlowExpr.Format(parts, _, _) =>
      parts.foldLeft(EffectSet.empty)((acc, part) => acc ++ inferExpr(part))
    case FlowExpr.Call(_, calleeName, args) =>
      val calleeEffects = blockEffects
        .get(calleeName)
        .orElse(builtinEffects.get(calleeName))
        .orElse(visibleFlowEffects.get(calleeName))
        .getOrElse(EffectSet.empty)
      args.foldLeft(calleeEffects)((acc, arg) => acc ++ inferExpr(arg))
    case FlowExpr.Do(region)                              => inferRegion(region)
    case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
      inferExpr(cond) ++ inferExpr(thenBranch) ++ inferExpr(elseBranch)
    case FlowExpr.Match(scrutinee, cases, defaultBranch, _) =>
      val caseEffects = cases.foldLeft(EffectSet.empty)((acc, arm) => acc ++ inferExpr(arm.body))
      inferExpr(scrutinee) ++ caseEffects ++ defaultBranch.fold(EffectSet.empty)(inferExpr)
    case FlowExpr.Yield(value) => inferExpr(value)
    case FlowExpr.Recur(args)  => args.foldLeft(EffectSet.empty)((acc, arg) => acc ++ inferExpr(arg))
    case FlowExpr.Loop(bindings, body) =>
      bindings.foldLeft(inferLoopBody(body))((acc, binding) => acc ++ inferExpr(binding.initialValue))

  def inferStmt(stmt: FlowStmt): EffectSet =
    FlowStmt.expressions(stmt).foldLeft(EffectSet.empty)((acc, expr) => acc ++ inferExpr(expr))

  private def inferRegion(region: FlowRegion): EffectSet =
    region.statements.foldLeft(inferExpr(region.result))((acc, stmt) => acc ++ inferStmt(stmt))

  private def inferLoopBody(body: LoopBody): EffectSet =
    body.statements.foldLeft(inferExpr(body.result))((acc, stmt) => acc ++ inferStmt(stmt))
