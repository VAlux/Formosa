package lang.ir

import lang.StructDef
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

  /** Render sub-flow as a corresponding C file content */
  def renderFlow(
      includeTypes: String,
      cName: String,
      retType: String,
      params: String,
      externs: String,
      calls: String,
      returnSrc: String
  ): String =
    s"""|${includeTypes}
        |#include <string.h>
        |
        |$externs
        |
        |$retType $cName($params) {
        |  $calls
        |  return $returnSrc;
        |}""".stripMargin
