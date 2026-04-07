package lang.source

import scala.annotation.targetName
import lang.FormosaTypeMapping.{getFormat, mapType, parseArgument}
import lang.{BlockDef, BuiltinDef, NormalizedFlow, OrderedFlow, Port, StructDef}
import prompt.CGenerationPrompt

object SourceTemplateEngine:

  /** Renders C typedef definitions for all given structs in declaration order. */
  def renderStructTypedefs(structs: List[StructDef]): String =
    if structs.isEmpty then ""
    else
      structs
        .map { struct =>
          val fields = struct.fields.map(f => s"${mapType(f.tpe, structs.map(_.name).toSet)} ${f.name};").mkString("\n")
          s"""typedef struct {
             |  $fields
             |} ${struct.name};""".stripMargin
        }
        .mkString("\n")

  /** Generates the shared `types.h` header containing all struct typedef definitions. */
  def renderTypesHeader(structs: List[StructDef]): String =
    if structs.isEmpty then "#pragma once\n"
    else s"""#pragma once
         |#include <stdint.h>
         |
         |${renderStructTypedefs(structs)}""".stripMargin

  /** Renders main C function as a final program entrypoint */
  def renderMain(
      includeTypes: String,
      expectedArgc: Int,
      externs: String,
      usageArgs: String,
      inputDecls: String,
      calls: String,
      output: String
  ): String =
    s"""|${includeTypes}#include <stdio.h>
        |#include <stdlib.h>
        |#include <string.h>
        |
        |$externs
        |
        |int main(int argc, char** argv) {
        |  if (argc != $expectedArgc) {
        |    fprintf(stderr, "Usage: %s $usageArgs\\n", argv[0]);
        |    return 1;
        |  }
        |
        |  $inputDecls
        |  $calls
        |  $output
        |
        |  return 0;
        |}""".stripMargin

  /** Render sub-flow as a corresponding C file content. `returnSrc` is None for void flows. */
  def renderFlow(
      includeTypes: String,
      cName: String,
      retType: String,
      params: String,
      externs: String,
      calls: String,
      returnSrc: Option[String]
  ): String =
    val body = returnSrc match
      case Some(src) => s"$calls\n  return $src;"
      case None      => calls
    s"""|${includeTypes}
        |#include <string.h>
        |
        |$externs
        |
        |$retType $cName($params) {
        |  $body
        |}""".stripMargin

  /** Renders CLI usage placeholders for a legacy normalized flow. */
  def renderUsageArgs(flow: NormalizedFlow, structNames: Set[String]): String =
    flow.inputs.map(p => s"<${p.name}:${mapType(p.tpe, structNames)}>").mkString(" ")

  /** Renders CLI usage placeholders for an ordered structured flow. */
  def renderUsageArgs(flow: OrderedFlow, structNames: Set[String]): String =
    flow.inputs.map(p => s"<${p.name}:${mapType(p.tpe, structNames)}>").mkString(" ")

  /** Renders argv parsing declarations for a legacy normalized flow's inputs. */
  def renderInputDeclarations(flow: NormalizedFlow, structNames: Set[String]): String =
    flow.inputs.zipWithIndex
      .map { case (port, i) =>
        s"${mapType(port.tpe, structNames)} in_${port.name} = ${parseArgument(port.tpe, i + 1)};"
      }
      .mkString("\n")

  /** Renders argv parsing declarations for an ordered structured flow's inputs. */
  def renderInputDeclarations(flow: OrderedFlow, structNames: Set[String]): String =
    flow.inputs.zipWithIndex
      .map { case (port, i) =>
        s"${mapType(port.tpe, structNames)} in_${port.name} = ${parseArgument(port.tpe, i + 1)};"
      }
      .mkString("\n")

  /** Produces `extern` forward declarations for callees in the legacy normalized flow backend. */
  @targetName("externDeclsNormalized")
  def externDecls(
      calleeNames: List[String],
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, NormalizedFlow],
      structNames: Set[String] = Set.empty,
      builtinDefs: Map[String, BuiltinDef] = Map.empty
  ): String =
    calleeNames
      .flatMap { name =>
        blockDefs
          .get(name)
          .map(block => renderExternDeclaration(structNames, name, block))
          .orElse(builtinDefs.get(name).map(builtin => renderExternDeclaration(structNames, name, builtin)))
          .orElse(allFlows.get(name).map(subFlow => renderExternDeclaration(structNames, name, subFlow)))
      }
      .mkString("\n")

  /** Produces `extern` forward declarations for blocks, builtins, and ordered sub-flows. */
  @targetName("externDeclsOrdered")
  def externDecls(
      calleeNames: List[String],
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, OrderedFlow],
      structNames: Set[String],
      builtinDefs: Map[String, BuiltinDef]
  ): String =
    calleeNames
      .flatMap { name =>
        blockDefs
          .get(name)
          .map(block => renderExternDeclaration(structNames, name, block))
          .orElse(builtinDefs.get(name).map(builtin => renderExternDeclaration(structNames, name, builtin)))
          .orElse(allFlows.get(name).map(subFlow => renderExternDeclaration(structNames, name, subFlow)))
      }
      .mkString("\n")

  /** Renders an `extern` declaration for a legacy normalized sub-flow. */
  def renderExternDeclaration(structNames: Set[String], name: String, flow: NormalizedFlow): String = {
    val params: String = getFlowParams(structNames, flow)
    val retType = mapType(flow.output.tpe, structNames)
    val sanitizedName = CGenerationPrompt.sanitizeName(name)
    s"extern $retType $sanitizedName($params);"
  }

  /** Renders an `extern` declaration for an ordered structured sub-flow. */
  def renderExternDeclaration(structNames: Set[String], name: String, flow: OrderedFlow): String = {
    val params: String = getFlowParams(structNames, flow)
    val retType = mapType(flow.output.tpe, structNames)
    val sanitizedName = CGenerationPrompt.sanitizeName(name)
    s"extern $retType $sanitizedName($params);"
  }

  /** Renders an `extern` declaration for a crystallized block implementation. */
  def renderExternDeclaration(structNames: Set[String], name: String, block: BlockDef): String = {
    val params = getBlockParams(block, structNames)
    val retType = mapType(block.output.tpe, structNames)
    val sanitizedName = CGenerationPrompt.sanitizeName(name)
    s"extern $retType $sanitizedName($params);"
  }

  /** Renders an `extern` declaration for a runtime-backed builtin implementation. */
  def renderExternDeclaration(structNames: Set[String], name: String, builtin: BuiltinDef): String = {
    val params = getBuiltinParams(builtin, structNames)
    val retType = mapType(builtin.output.tpe, structNames)
    val sanitizedName = CGenerationPrompt.sanitizeName(name)
    s"extern $retType $sanitizedName($params);"
  }

  /** Renders C parameters for a legacy normalized sub-flow. */
  def getFlowParams(structNames: Set[String], subFlow: NormalizedFlow): String =
    subFlow.inputs.map(port => s"${mapType(port.tpe, structNames)} in_${port.name}").mkString(", ")

  /** Renders C parameters for an ordered structured sub-flow. */
  def getFlowParams(structNames: Set[String], subFlow: OrderedFlow): String =
    subFlow.inputs.map(port => s"${mapType(port.tpe, structNames)} in_${port.name}").mkString(", ")

  /** Renders C parameters for a crystallized block implementation. */
  def getBlockParams(block: BlockDef, structNames: Set[String] = Set.empty): String =
    block.inputs.map(port => s"${mapType(port.tpe, structNames)} ${port.name}").mkString(", ")

  /** Renders C parameters for a runtime-backed builtin implementation. */
  def getBuiltinParams(builtin: BuiltinDef, structNames: Set[String] = Set.empty): String =
    builtin.inputs.map(port => s"${mapType(port.tpe, structNames)} ${port.name}").mkString(", ")

  /** Renders the C preamble prepended to a block source file (stdint.h, optional string.h, and struct typedefs). */
  def renderBlockPreamble(stringInclude: String, structTypedefs: String): String =
    s"#include <stdint.h>\n${stringInclude}${structTypedefs}"

  /** Renders a C test case block for a struct-typed return value. */
  def renderStructTestCase(
      retType: String,
      cName: String,
      args: String,
      expected: String,
      fieldConds: String,
      failFmt: String,
      failPrintf: String,
      i: Int
  ): String =
    s"""|{
        |  $retType got = $cName($args);
        |  $retType exp = $expected;
        |  if ($fieldConds) {
        |    printf("FAIL example $i: got {$failFmt}\\n", $failPrintf);
        |    failed = 1;
        |  }
        |}
        """.stripMargin

  /** Renders a C test case block for a scalar-typed return value. */
  def renderScalarTestCase(
      retType: String,
      cName: String,
      args: String,
      expected: String,
      cond: String,
      argsMsg: String,
      expectedMsg: String,
      format: String,
      i: Int
  ): String =
    s"""|{
        |  $retType got = $cName($args);
        |  if ($cond) {
        |    printf("FAIL example $i: $cName($argsMsg) expected $expectedMsg got $format\\n", got);
        |    failed = 1;
        |  }
        |}
        """.stripMargin

  /** Renders a complete C validation harness file for a block. */
  def renderValidationHarness(
      structTypedefs: String,
      extraIncludes: String,
      retType: String,
      cName: String,
      params: String,
      decl: String,
      tests: String,
      check: String
  ): String =
    s"""|#include <stdint.h>
        |#include <stdio.h>
        |$extraIncludes
        |
        |$structTypedefs$retType $cName($params);
        |
        |int main(void) {
        |  $decl$tests$check
        |  return 0;
        |}""".stripMargin

  /** Renders a C call statement. For void functions emits a bare call; otherwise assigns to the provided wire
    * variable name.
    */
  def renderCallAssignment(retType: String, wireName: String, cName: String, args: String): String =
    if retType == "void" then s"$cName($args);"
    else s"$retType $wireName = $cName($args);"

  /** Renders the output printf statement for a flow's result port. Returns "" for unit-typed ports. */
  def renderOutputStatement(outPort: Port, outSrc: String, structMap: Map[String, StructDef]): String =
    if outPort.tpe == "unit" then return ""
    structMap.get(outPort.tpe) match
      case Some(sd) =>
        val fmt  = sd.fields.map(f => s""""${f.name}": ${getFormat(f.tpe)}""").mkString(", ")
        val args = sd.fields.map(f => s"$outSrc.${f.name}").mkString(", ")
        s"""printf("{$fmt}\\n", $args);"""
      case None =>
        s"""printf("${outPort.name} = ${getFormat(outPort.tpe)}\\n", $outSrc);"""
