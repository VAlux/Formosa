package lang.compiler

import _root_.backend.go.FormosaGoTypeMapping.{mapType, sanitizeName}
import lang.model.flow.Flow.StructDef
import lang.model.flow.OrderedFlow
import lang.model.{StaticAssetDef, BuiltinDef, FormosaType, GeneratedCallableDef}
import _root_.backend.go.source.GoSourceTemplateEngine

/** Emits Go for the ordered structured flow IR. */
object StructuredFlowGoGenerator:
  import FlowGoSourceGenerator.*

  def renderMain(
      flow: OrderedFlow,
      assets: Map[String, StaticAssetDef],
      builtinDefs: Map[String, BuiltinDef],
      allFlows: Map[String, OrderedFlow],
      structs: List[StructDef],
      generatedDefs: Map[String, GeneratedCallableDef] = Map.empty
  ): String =
    val structMap = structs.map(s => s.name -> s).toMap
    val usageArgs = GoSourceTemplateEngine.renderUsageArgs(flow, structs.map(_.name).toSet)
    val inputDecls = GoSourceTemplateEngine.renderInputDeclarations(flow, structs.map(_.name).toSet)
    val initial = initialEnv(flow.inputs, structMap, assets, builtinDefs, allFlows, generatedDefs)
      .copy(indexOwner = Some(s"flow '${flow.name}'"))
    val (statementLines, finalEnv) = renderFlowBody(flow, initial)
    val output =
      if flow.output.tpe == FormosaType.Unit then ""
      else
        val outVar = finalEnv.names.getOrElse(
          flow.output.name,
          sys.error(s"Flow '${flow.name}' never assigns '${flow.output.name}'")
        )
        GoSourceTemplateEngine.renderOutputStatement(flow.output, outVar, structMap)
    GoSourceTemplateEngine.renderMain(
      expectedArgc = flow.inputs.size + 1,
      usageArgs = usageArgs,
      inputDecls = inputDecls,
      calls = statementLines.mkString("\n"),
      output = output
    )

  def renderFlow(
      flow: OrderedFlow,
      assets: Map[String, StaticAssetDef],
      builtinDefs: Map[String, BuiltinDef],
      allFlows: Map[String, OrderedFlow],
      structs: List[StructDef],
      generatedDefs: Map[String, GeneratedCallableDef] = Map.empty,
      packageName: String = "main",
      callableName: String => String = sanitizeName,
      checkIndexes: Boolean = false
  ): String =
    val structMap = structs.map(s => s.name -> s).toMap
    val params = GoSourceTemplateEngine.getFlowParams(structs.map(_.name).toSet, flow)
    val initial = initialEnv(flow.inputs, structMap, assets, builtinDefs, allFlows, generatedDefs)
      .copy(callableName = callableName, indexOwner = Option.when(checkIndexes)(s"flow '${flow.name}'"))
    val (statementLines, finalEnv) = renderFlowBody(flow, initial)
    val returnSrc =
      if flow.output.tpe == FormosaType.Unit then None
      else
        Some(
          finalEnv.names
            .getOrElse(flow.output.name, sys.error(s"Flow '${flow.name}' never assigns '${flow.output.name}'"))
        )
    GoSourceTemplateEngine.renderFlow(
      callableName(flow.name),
      mapType(flow.output.tpe),
      params,
      statementLines.mkString("\n"),
      returnSrc,
      packageName,
      imports(flow.statements)
    )

  private def renderFlowBody(flow: OrderedFlow, env: Env): (List[String], Env) =
    emitStatements(flow.statements, env)
