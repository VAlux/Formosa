package lang.ir

import lang.FormosaToCTypeMapping.{getFormat, mapType, parseArgument}
import lang.{BlockDef, Flow, Port, StructDef}
import prompt.CGenerationPrompt
import prompt.CGenerationPrompt.cType

object IRTemplateEngine:

  /** Renders C typedef definitions for all given structs in declaration order. */
  def renderStructTypedefs(structs: List[StructDef]): String =
    if structs.isEmpty then ""
    else
      structs
        .map { struct =>
          val fields = struct.fields.map(f => s"${cType(f.tpe, structs.map(_.name).toSet)} ${f.name};").mkString("\n")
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

  def renderUsageArgs(flow: Flow, structNames: Set[String]): String =
    flow.inputs.map(p => s"<${p.name}:${mapType(p.tpe, structNames)}>").mkString(" ")

  def renderInputDeclarations(flow: Flow, structNames: Set[String]): String =
    flow.inputs.zipWithIndex
      .map { case (port, i) =>
        s"${mapType(port.tpe, structNames)} in_${port.name} = ${parseArgument(port.tpe, i + 1)};"
      }
      .mkString("\n")

  /** Produces `extern` forward declarations for a list of callee names (blocks and sub-flows). */
  def externDecls(
      calleeNames: List[String],
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, Flow],
      structNames: Set[String] = Set.empty
  ): String =
    calleeNames
      .flatMap { name =>
        blockDefs
          .get(name)
          .map(block => renderExternDeclaration(structNames, name, block))
          .orElse(allFlows.get(name).map(subFlow => renderExternDeclaration(structNames, name, subFlow)))
      }
      .mkString("\n")

  def renderExternDeclaration(structNames: Set[String], name: String, flow: Flow): String = {
    val params: String = getFlowParams(structNames, flow)
    val retType = mapType(flow.output.tpe, structNames)
    val sanitizedName = CGenerationPrompt.sanitizeName(name)
    s"extern $retType $sanitizedName($params);"
  }

  def renderExternDeclaration(structNames: Set[String], name: String, block: BlockDef): String = {
    val params = getBlockParams(block, structNames)
    val retType = mapType(block.output.tpe, structNames)
    val sanitizedName = CGenerationPrompt.sanitizeName(name)
    s"extern $retType $sanitizedName($params);"
  }

  def getFlowParams(structNames: Set[String], subFlow: Flow): String =
    subFlow.inputs.map(port => s"${mapType(port.tpe, structNames)} in_${port.name}").mkString(", ")

  def getBlockParams(block: BlockDef, structNames: Set[String] = Set.empty): String =
    block.inputs.map(port => s"${mapType(port.tpe, structNames)} ${port.name}").mkString(", ")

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

  /** Renders a C call statement. For void functions emits a bare call; otherwise assigns to a wire variable. */
  def renderCallAssignment(retType: String, cName: String, args: String): String =
    if retType == "void" then s"$cName($args);"
    else s"$retType wire_$cName = $cName($args);"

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
