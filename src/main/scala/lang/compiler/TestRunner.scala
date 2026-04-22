package lang.compiler

import entrypoint.Core
import lang.*
import lang.source.SourceTemplateEngine
import logging.Logger
import prompt.CGenerationPrompt

object TestRunner:
  def run(core: Core)(program: ProgramDef): Unit =
    val testedFlows = program.flows.filter(_.tests.nonEmpty)
    if testedFlows.isEmpty then
      Logger.info("test", "no pure flow tests found")
      return

    val sourceFlowMap = program.flows.map(flow => flow.name -> flow).toMap
    val orderedFlowMap = program.orderedFlows.map(flow => flow.name -> flow).toMap
    val blockMap = program.blocks.map(block => block.name -> block).toMap
    val builtinMap = program.builtins.map(builtin => builtin.name -> builtin).toMap
    val includeTypes = SourceTemplateEngine.renderTypesHeader(program.structs) + "\n"

    testedFlows.foreach { rootFlow =>
      if rootFlow.effectiveEffects.nonEmpty then
        sys.error(s"Flow '${rootFlow.name}' is effectful and cannot define #### Tests in V1")

      val reachableFlows = collection.mutable.LinkedHashMap.empty[String, OrderedFlow]
      val crystallizedBlocks = collection.mutable.LinkedHashMap.empty[String, Block]

      def loadBlock(blockName: String): Unit =
        crystallizedBlocks
          .get(blockName)
          .fold {
            val blockDef = blockMap.getOrElse(
              blockName,
              sys.error(s"Unknown block '$blockName' referenced from flow test '${rootFlow.name}'")
            )
            if blockDef.effectiveEffects.nonEmpty then
              sys.error(
                s"Flow test '${rootFlow.name}' reached effectful block '$blockName', which is not allowed in V1"
              )
            val block =
              core.blockStorage
                .tryLoad(blockDef, program.structs)
                .orElse(StdlibBundle.tryLoadBlock(blockDef, program.structs))
                .getOrElse(
                  sys.error(
                    s"Flow test '${rootFlow.name}' reached fluid block '$blockName'. Crystallize or re-crystallize '$blockName' before running tests."
                  )
                )
            crystallizedBlocks += blockName -> block
          }(_ => ())

      def visitFlow(flowName: String, includeTests: Boolean): Unit =
        if !reachableFlows.contains(flowName) then
          val sourceFlow = sourceFlowMap.getOrElse(
            flowName,
            sys.error(s"Unknown flow '$flowName' referenced from flow test '${rootFlow.name}'")
          )
          if sourceFlow.effectiveEffects.nonEmpty then
            sys.error(s"Flow test '${rootFlow.name}' reached effectful flow '$flowName', which is not allowed in V1")
          val orderedFlow = orderedFlowMap.getOrElse(flowName, sys.error(s"Missing ordered flow for '$flowName'"))
          reachableFlows += flowName -> orderedFlow
          val directCallees =
            sourceFlow.statements.flatMap(collectStmtCallees).toSet ++
              (if includeTests then sourceFlow.tests.flatMap(collectTestCallees).toSet else Set.empty[String])
          directCallees.toList.sorted.foreach { callee =>
            if orderedFlowMap.contains(callee) then visitFlow(callee, includeTests = false)
            else if blockMap.contains(callee) then loadBlock(callee)
            else if builtinMap.contains(callee) then
              sys.error(s"Flow test '${rootFlow.name}' reached effectful builtin '$callee', which is not allowed in V1")
            else sys.error(s"Unknown callable '$callee' referenced from flow test '${rootFlow.name}'")
          }

      visitFlow(rootFlow.name, includeTests = true)

      val blockDefs = crystallizedBlocks.values.map(block => block.definition.name -> block.definition).toMap
      val orderedDeps = reachableFlows.toMap
      val flowSources = orderedDeps.values.toList.sortBy(_.name).map { flow =>
        s"${CGenerationPrompt.sanitizeName(flow.name)}.c" ->
          StructuredFlowCGenerator.renderFlow(flow, blockDefs, Map.empty, orderedDeps, program.structs, includeTypes)
      }
      val blockSources = crystallizedBlocks.values.toList.sortBy(_.definition.name).map { block =>
        s"${CGenerationPrompt.sanitizeName(block.definition.name)}.c" -> block.cSource
      }
      val harness = TestHarnessGenerator.renderCallableTests(
        callableName = rootFlow.name,
        tests = rootFlow.tests,
        blockDefs = blockDefs,
        builtinDefs = Map.empty,
        allFlows = orderedDeps,
        structs = program.structs
      )

      Logger.info("test", s"running ${rootFlow.tests.size} test(s) for flow '${rootFlow.name}'")
      val result = ClangCompiler.compileAndRun(flowSources ++ blockSources ++ List("harness.c" -> harness), "clang")
      if !result.success then
        sys.error(
          s"Flow tests failed for '${rootFlow.name}'.\nstdout: ${result.stdout}\nstderr: ${result.stderr}"
        )
      Logger.info("test", s"✓ flow '${rootFlow.name}' tests passed")
    }

  private def collectExprCallees(expr: FlowExpr): Set[String] = expr match
    case FlowExpr.Var(_) | FlowExpr.Literal(_) => Set.empty
    case FlowExpr.StructLiteral(fields) =>
      fields.flatMap { case (_, value) => collectExprCallees(value) }.toSet
    case FlowExpr.ArrayLiteral(items) =>
      items.flatMap(collectExprCallees).toSet
    case FlowExpr.Field(target, _) =>
      collectExprCallees(target)
    case FlowExpr.Index(target, index) =>
      collectExprCallees(target) ++ collectExprCallees(index)
    case FlowExpr.Call(_, calleeName, args) =>
      Set(calleeName) ++ args.flatMap(collectExprCallees)
    case FlowExpr.Do(region) =>
      region.statements.flatMap(collectStmtCallees).toSet ++ collectExprCallees(region.result)
    case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
      collectExprCallees(cond) ++ collectExprCallees(thenBranch) ++ collectExprCallees(elseBranch)
    case FlowExpr.Match(scrutinee, cases, defaultBranch, _) =>
      collectExprCallees(scrutinee) ++
        cases.flatMap(arm => collectExprCallees(arm.body)).toSet ++
        defaultBranch.toSet.flatMap(collectExprCallees)
    case FlowExpr.Yield(value) =>
      collectExprCallees(value)
    case FlowExpr.Recur(args) =>
      args.flatMap(collectExprCallees).toSet
    case FlowExpr.Loop(bindings, body) =>
      bindings.flatMap(binding => collectExprCallees(binding.initialValue)).toSet ++
        body.statements.flatMap(collectStmtCallees).toSet ++
        collectExprCallees(body.result)

  private def collectStmtCallees(stmt: FlowStmt): Set[String] = stmt match
    case FlowStmt.Let(FlowBinding(_, expr)) => collectExprCallees(expr)
    case FlowStmt.Discard(expr)             => collectExprCallees(expr)

  private def collectTestCallees(test: CallableTest): Set[String] =
    test.statements.flatMap {
      case TestStmt.Flow(stmt) => collectStmtCallees(stmt)
      case TestStmt.Expect(TestAssertion.Bool(expr), _) =>
        collectExprCallees(expr)
      case TestStmt.Expect(TestAssertion.Compare(lhs, _, rhs), _) =>
        collectExprCallees(lhs) ++ collectExprCallees(rhs)
    }.toSet
