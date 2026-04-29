package lang.compiler

import lang.*
import lang.FormosaTypeMapping.mapType
import lang.model.flow.Flow.StructDef
import lang.model.flow.OrderedFlow
import lang.model.{BlockDef, BuiltinDef, FormosaType, GeneratedCallableDef}
import lang.source.{SourceTemplateEngine, WebSourceGenerator}
import prompt.CGenerationPrompt

/** Emits C for the ordered structured flow IR. */
object StructuredFlowCGenerator:
  import FlowSourceGenerator.*

  def renderMain(
      flow: OrderedFlow,
      blockDefs: Map[String, BlockDef],
      builtinDefs: Map[String, BuiltinDef],
      allFlows: Map[String, OrderedFlow],
      structs: List[StructDef],
      includeTypes: String,
      generatedDefs: Map[String, GeneratedCallableDef] = Map.empty
  ): String =
    val structNames = structs.map(_.name).toSet
    val structMap = structs.map(s => s.name -> s).toMap
    val externs = SourceTemplateEngine.externDecls(
      OrderedFlow.getCalleeNames(flow).toList.sorted,
      blockDefs,
      allFlows,
      structNames,
      builtinDefs,
      generatedDefs
    )
    val usageArgs = SourceTemplateEngine.renderUsageArgs(flow, structNames)
    val inputDecls = SourceTemplateEngine.renderInputDeclarations(flow, structNames)
    val initial = initialEnv(flow.inputs, structMap, blockDefs, builtinDefs, allFlows, generatedDefs)
    val (statementLines, finalEnv) = renderFlowBody(flow, initial)
    val localTypeHeader = localArrayHeader(finalEnv, structs, flow.inputs.map(_.tpe) :+ flow.output.tpe)
    val jsonSupport = WebSourceGenerator.renderJsonSupport(finalEnv.jsonTypes, structs)
    val output =
      if flow.output.tpe == FormosaType.Unit then ""
      else
        val outVar = finalEnv.names.getOrElse(
          flow.output.name,
          sys.error(s"Flow '${flow.name}' never assigns '${flow.output.name}'")
        )
        SourceTemplateEngine.renderOutputStatement(flow.output, outVar, structMap)
    SourceTemplateEngine.renderMain(
      includeTypes + localTypeHeader + jsonSupport,
      flow.inputs.size + 1,
      externs,
      usageArgs,
      inputDecls,
      statementLines.mkString("\n"),
      output
    )

  def renderFlow(
      flow: OrderedFlow,
      blockDefs: Map[String, BlockDef],
      builtinDefs: Map[String, BuiltinDef],
      allFlows: Map[String, OrderedFlow],
      structs: List[StructDef],
      includeTypes: String,
      generatedDefs: Map[String, GeneratedCallableDef] = Map.empty
  ): String =
    val structNames = structs.map(_.name).toSet
    val structMap = structs.map(s => s.name -> s).toMap
    val externs = SourceTemplateEngine.externDecls(
      OrderedFlow.getCalleeNames(flow).toList.sorted,
      blockDefs,
      allFlows,
      structNames,
      builtinDefs,
      generatedDefs
    )
    val params = SourceTemplateEngine.getFlowParams(structNames, flow)
    val initial = initialEnv(flow.inputs, structMap, blockDefs, builtinDefs, allFlows, generatedDefs)
    val (statementLines, finalEnv) = renderFlowBody(flow, initial)
    val localTypeHeader = localArrayHeader(finalEnv, structs, flow.inputs.map(_.tpe) :+ flow.output.tpe)
    val jsonSupport = WebSourceGenerator.renderJsonSupport(finalEnv.jsonTypes, structs)
    val returnSrc =
      if flow.output.tpe == FormosaType.Unit then None
      else
        Some(
          finalEnv.names
            .getOrElse(flow.output.name, sys.error(s"Flow '${flow.name}' never assigns '${flow.output.name}'"))
        )
    SourceTemplateEngine.renderFlow(
      includeTypes + localTypeHeader + jsonSupport,
      CGenerationPrompt.sanitizeName(flow.name),
      mapType(flow.output.tpe),
      params,
      externs,
      statementLines.mkString("\n"),
      returnSrc
    )

  private def renderFlowBody(flow: OrderedFlow, env: Env): (List[String], Env) =
    emitStatements(flow.statements, env)
