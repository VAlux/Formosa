package lang.compiler

import lang.FormosaGoTypeMapping.{mapType, sanitizeName}
import lang.model.flow.Flow.StructDef
import lang.model.flow.OrderedFlow
import lang.model.{BlockDef, BuiltinDef, FormosaType, GeneratedCallableDef}
import lang.source.SourceTemplateEngine

/** Emits Go for the ordered structured flow IR. */
object StructuredFlowGoGenerator:
  import FlowGoSourceGenerator.*

  def renderMain(
      flow: OrderedFlow,
      blockDefs: Map[String, BlockDef],
      builtinDefs: Map[String, BuiltinDef],
      allFlows: Map[String, OrderedFlow],
      structs: List[StructDef],
      generatedDefs: Map[String, GeneratedCallableDef] = Map.empty
  ): String =
    val structMap = structs.map(s => s.name -> s).toMap
    val usageArgs = SourceTemplateEngine.renderUsageArgs(flow, structs.map(_.name).toSet)
    val inputDecls = SourceTemplateEngine.renderInputDeclarations(flow, structs.map(_.name).toSet)
    val initial = initialEnv(flow.inputs, structMap, blockDefs, builtinDefs, allFlows, generatedDefs)
    val (statementLines, finalEnv) = renderFlowBody(flow, initial)
    val output =
      if flow.output.tpe == FormosaType.Unit then ""
      else
        val outVar = finalEnv.names.getOrElse(
          flow.output.name,
          sys.error(s"Flow '${flow.name}' never assigns '${flow.output.name}'")
        )
        SourceTemplateEngine.renderOutputStatement(flow.output, outVar, structMap)
    SourceTemplateEngine.renderMain(
      expectedArgc = flow.inputs.size + 1,
      usageArgs = usageArgs,
      inputDecls = inputDecls,
      calls = statementLines.mkString("\n"),
      output = output
    )

  def renderFlow(
      flow: OrderedFlow,
      blockDefs: Map[String, BlockDef],
      builtinDefs: Map[String, BuiltinDef],
      allFlows: Map[String, OrderedFlow],
      structs: List[StructDef],
      generatedDefs: Map[String, GeneratedCallableDef] = Map.empty
  ): String =
    val structMap = structs.map(s => s.name -> s).toMap
    val params = SourceTemplateEngine.getFlowParams(structs.map(_.name).toSet, flow)
    val initial = initialEnv(flow.inputs, structMap, blockDefs, builtinDefs, allFlows, generatedDefs)
    val (statementLines, finalEnv) = renderFlowBody(flow, initial)
    val returnSrc =
      if flow.output.tpe == FormosaType.Unit then None
      else
        Some(
          finalEnv.names
            .getOrElse(flow.output.name, sys.error(s"Flow '${flow.name}' never assigns '${flow.output.name}'"))
        )
    SourceTemplateEngine.renderFlow(
      sanitizeName(flow.name),
      mapType(flow.output.tpe),
      params,
      statementLines.mkString("\n"),
      returnSrc
    )

  private def renderFlowBody(flow: OrderedFlow, env: Env): (List[String], Env) =
    emitStatements(flow.statements, env)
