package lang.source

import scala.annotation.targetName
import lang.FormosaTypeMapping.{arrayTypeName, getFormat, mapType, parseArgument}
import lang.{BlockDef, BuiltinDef, FormosaType, NormalizedFlow, OrderedFlow, Port, StructDef}
import prompt.CGenerationPrompt

object SourceTemplateEngine:

  /** Returns the nesting depth of an array type so nested wrappers can be emitted inside-out. */
  private def arrayDepth(tpe: FormosaType): Int = tpe match
    case FormosaType.Array(elementType, _) => 1 + arrayDepth(elementType)
    case _                                 => 0

  /** Collects every array wrapper type that must be declared for the provided structs and extra signature types. */
  private def referencedArrayTypes(structs: List[StructDef], extraTypes: Iterable[FormosaType] = Nil): List[FormosaType.Array] =
    val structFieldTypes = structs.flatMap(_.fields.map(_.tpe))
    FormosaType.collectArrayTypes(structFieldTypes ++ extraTypes)
      .toList
      .sortBy(arrayType => (arrayDepth(arrayType.elementType), arrayType.render))

  /** Renders generated C typedefs for all referenced array wrapper types. */
  private def renderArrayTypedefs(structs: List[StructDef], extraTypes: Iterable[FormosaType] = Nil): String =
    referencedArrayTypes(structs, extraTypes)
      .map { arrayType =>
        s"""typedef struct {
           |  ${mapType(arrayType.elementType)} data[${arrayType.size}];
           |} ${arrayTypeName(arrayType)};""".stripMargin
      }
      .mkString("\n")

  /** Renders C typedef definitions for all given structs in declaration order.
    *
    * Array wrapper typedefs are emitted first so structs may reference them in their field declarations.
    */
  def renderStructTypedefs(structs: List[StructDef], extraTypes: Iterable[FormosaType] = Nil): String =
    val arrayTypedefs = renderArrayTypedefs(structs, extraTypes)
    
    val structTypedefs =
      structs
        .map { struct =>
          val fields = struct.fields.map(f => s"${mapType(f.tpe)} ${f.name};").mkString("\n")
          s"""typedef struct {
             |  $fields
             |} ${struct.name};""".stripMargin
        }
        .mkString("\n")

    List(arrayTypedefs, structTypedefs).filter(_.nonEmpty).mkString("\n")

  /** Generates the shared `types.h` header containing all struct and array typedef definitions. */
  def renderTypesHeader(structs: List[StructDef], extraTypes: Iterable[FormosaType] = Nil): String =
    val typedefs = renderStructTypedefs(structs, extraTypes)
    if typedefs.isEmpty then "#pragma once\n"
    else s"""#pragma once
         |#include <stdint.h>
         |
         |$typedefs""".stripMargin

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
    flow.inputs.map(p => s"<${p.name}:${p.tpe.render}>").mkString(" ")

  /** Renders CLI usage placeholders for an ordered structured flow. */
  def renderUsageArgs(flow: OrderedFlow, structNames: Set[String]): String =
    flow.inputs.map(p => s"<${p.name}:${p.tpe.render}>").mkString(" ")

  /** Renders argv parsing declarations for a legacy normalized flow's inputs. */
  def renderInputDeclarations(flow: NormalizedFlow, structNames: Set[String]): String =
    flow.inputs.zipWithIndex
      .map { case (port, i) =>
        s"${mapType(port.tpe)} in_${port.name} = ${parseArgument(port.tpe, i + 1)};"
      }
      .mkString("\n")

  /** Renders argv parsing declarations for an ordered structured flow's inputs. */
  def renderInputDeclarations(flow: OrderedFlow, structNames: Set[String]): String =
    flow.inputs.zipWithIndex
      .map { case (port, i) =>
        s"${mapType(port.tpe)} in_${port.name} = ${parseArgument(port.tpe, i + 1)};"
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
  def renderExternDeclaration(structNames: Set[String], name: String, flow: NormalizedFlow): String =
    val params: String = getFlowParams(structNames, flow)
    val retType = mapType(flow.output.tpe)
    val sanitizedName = CGenerationPrompt.sanitizeName(name)
    s"extern $retType $sanitizedName($params);"

  /** Renders an `extern` declaration for an ordered structured sub-flow. */
  def renderExternDeclaration(structNames: Set[String], name: String, flow: OrderedFlow): String =
    val params: String = getFlowParams(structNames, flow)
    val retType = mapType(flow.output.tpe)
    val sanitizedName = CGenerationPrompt.sanitizeName(name)
    s"extern $retType $sanitizedName($params);"

  /** Renders an `extern` declaration for a crystallized block implementation. */
  def renderExternDeclaration(structNames: Set[String], name: String, block: BlockDef): String =
    val params = getBlockParams(block, structNames)
    val retType = mapType(block.output.tpe)
    val sanitizedName = CGenerationPrompt.sanitizeName(name)
    s"extern $retType $sanitizedName($params);"

  /** Renders an `extern` declaration for a runtime-backed builtin implementation. */
  def renderExternDeclaration(structNames: Set[String], name: String, builtin: BuiltinDef): String =
    val params = getBuiltinParams(builtin, structNames)
    val retType = mapType(builtin.output.tpe)
    val sanitizedName = CGenerationPrompt.sanitizeName(name)
    s"extern $retType $sanitizedName($params);"

  /** Renders C parameters for a legacy normalized sub-flow. */
  def getFlowParams(structNames: Set[String], subFlow: NormalizedFlow): String =
    subFlow.inputs.map(port => s"${mapType(port.tpe)} in_${port.name}").mkString(", ")

  /** Renders C parameters for an ordered structured sub-flow. */
  def getFlowParams(structNames: Set[String], subFlow: OrderedFlow): String =
    subFlow.inputs.map(port => s"${mapType(port.tpe)} in_${port.name}").mkString(", ")

  /** Renders C parameters for a crystallized block implementation. */
  def getBlockParams(block: BlockDef, structNames: Set[String] = Set.empty): String =
    block.inputs.map(port => s"${mapType(port.tpe)} ${port.name}").mkString(", ")

  /** Renders C parameters for a runtime-backed builtin implementation. */
  def getBuiltinParams(builtin: BuiltinDef, structNames: Set[String] = Set.empty): String =
    builtin.inputs.map(port => s"${mapType(port.tpe)} ${port.name}").mkString(", ")

  /** Renders the C preamble prepended to a block source file (stdint.h, optional string.h, and struct/array typedefs). */
  def renderBlockPreamble(stringInclude: String, typeTypedefs: String): String =
    s"#include <stdint.h>\n${stringInclude}${typeTypedefs}"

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
      typeTypedefs: String,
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
        |$typeTypedefs$retType $cName($params);
        |
        |int main(void) {
        |  $decl$tests$check
        |  return 0;
        |}""".stripMargin

  /** Renders a C call statement. For void functions emits a bare call; otherwise assigns to the provided wire variable name. */
  def renderCallAssignment(retType: String, wireName: String, cName: String, args: String): String =
    if retType == "void" then s"$cName($args);"
    else s"$retType $wireName = $cName($args);"

  /** Renders the output printf statement for a flow's result port.
    *
    * Composite values are printed recursively in JSON-like form so structs and fixed-size arrays remain inspectable
    * from the CLI without special-case code at call sites. Returns `""` for unit-typed ports.
    */
  def renderOutputStatement(outPort: Port, outSrc: String, structMap: Map[String, StructDef]): String =
    def renderScalarValue(tpe: FormosaType, src: String): String = tpe match
      case FormosaType.String => s"""printf("%s", $src);"""
      case other              => s"""printf("${getFormat(other)}", $src);"""

    def renderValue(tpe: FormosaType, src: String): List[String] = tpe match
      case FormosaType.Unit =>
        Nil
      case named @ FormosaType.Named(name) if structMap.contains(name) =>
        val sd = structMap(name)
        val prefix = List("""printf("{");""")
        val fieldLines = sd.fields.zipWithIndex.flatMap { case (field, idx) =>
          val sep = if idx == 0 then "" else ", "
          List(s"""printf("${sep}\\"${field.name}\\": ");""") ++ renderValue(field.tpe, s"$src.${field.name}")
        }
        prefix ++ fieldLines ++ List("""printf("}");""")
      case arrayType: FormosaType.Array =>
        val prefix = List("""printf("[");""")
        val itemLines = (0 until arrayType.size).toList.flatMap { idx =>
          val sep = if idx == 0 then "" else ", "
          List(s"""printf("${sep}");""") ++ renderValue(arrayType.elementType, s"$src.data[$idx]")
        }
        prefix ++ itemLines ++ List("""printf("]");""")
      case scalar =>
        List(renderScalarValue(scalar, src))

    if outPort.tpe == FormosaType.Unit then return ""
    (renderValue(outPort.tpe, outSrc) :+ """printf("\n");""").mkString("\n")
