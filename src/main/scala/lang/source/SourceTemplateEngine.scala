package lang.source

import lang.*
import lang.FormosaTypeMapping.{arrayTypeName, getFormat, mapType, parseArgument}
import lang.model.flow.Flow.StructDef
import lang.model.flow.OrderedFlow
import lang.model.GeneratedCallableDef.*
import lang.model.{BlockDef, BuiltinDef, DeriveFormat, FormosaType, GeneratedCallableDef, Port}
import lang.source.serialization.JsonSerialization
import prompt.CGenerationPrompt

import java.nio.charset.StandardCharsets
import scala.annotation.targetName
import scala.collection.mutable

object SourceTemplateEngine:
  private val BytesTypeName = "formosa_bytes"

  private enum TemplateToken:
    case Literal(value: String)
    case Escaped(path: List[String])
    case Raw(path: List[String])
    case Json(path: List[String])

  def validateAsset(asset: Asset, structs: List[StructDef]): List[String] =
    parseTemplate(asset.content) match
      case Left(message) => List(message)
      case Right(tokens) =>
        val structMap = structs.map(struct => struct.name -> struct).toMap
        tokens.flatMap {
          case TemplateToken.Literal(_) => Nil
          case TemplateToken.Escaped(path) =>
            validatePath(path, asset.inputs, structMap)
              .flatMap { tpe =>
                Either.cond(
                  tpe == FormosaType.String,
                  (),
                  s"Asset '${asset.name}' placeholder '${path.mkString(".")}' must be string, got '${tpe.render}'"
                )
              }
              .left
              .toOption
              .toList
          case TemplateToken.Raw(path) =>
            validatePath(path, asset.inputs, structMap)
              .flatMap { tpe =>
                Either.cond(
                  tpe == FormosaType.String,
                  (),
                  s"Asset '${asset.name}' raw placeholder '${path.mkString(".")}' must be string, got '${tpe.render}'"
                )
              }
              .left
              .toOption
              .toList
          case TemplateToken.Json(path) =>
            validatePath(path, asset.inputs, structMap)
              .flatMap(tpe => JsonSerialization.validateJsonType(tpe, structMap))
              .left
              .toOption
              .toList
        }

  def renderGeneratedCallable(
      generated: GeneratedCallableDef,
      structs: List[StructDef],
      includeTypes: String
  ): String =
    generated match
      case asset: Asset if asset.templated => renderTemplatedAsset(asset, structs, includeTypes)
      case asset: Asset                    => renderAsset(asset)
      case encoder: DerivedEncoder if encoder.format == DeriveFormat.Json =>
        JsonSerialization.renderJsonEncoder(encoder, structs, includeTypes)
      case decoder: DerivedDecoder if decoder.format == DeriveFormat.Json =>
        JsonSerialization.renderJsonDecoder(decoder, structs, includeTypes)
      case other =>
        sys.error(s"Unsupported generated derive format '${other.path}'")

  private def renderAsset(asset: Asset): String =
    val literal =
      cStringLiteralChunks(asset.content) match
        case Nil          => "\"\""
        case chunk :: Nil => s""""$chunk""""
        case chunks       => chunks.map(chunk => s""""$chunk"""").mkString("\n    ")
    CSourceResources.renderTemplate(
      "generated_asset_static.c.tmpl",
      Map(
        "functionName" -> CGenerationPrompt.sanitizeName(asset.name),
        "literal" -> literal
      )
    )

  private def renderTemplatedAsset(
      asset: Asset,
      structs: List[StructDef],
      includeTypes: String
  ): String =
    val tokens = parseTemplate(asset.content).fold(message => sys.error(message), identity)
    val structMap = structs.map(struct => struct.name -> struct).toMap
    val jsonTypes = tokens.collect { case TemplateToken.Json(path) => resolvePathType(path, asset.inputs, structMap) }
    val needsHtmlEscaping = tokens.exists {
      case TemplateToken.Escaped(_) => true
      case _                        => false
    }
    val supportFragments =
      List(CFragment.StringBuilder) ++
        Option.when(needsHtmlEscaping)(CFragment.HtmlEscape).toList ++
        Option.when(jsonTypes.nonEmpty)(CFragment.FmValueRuntime).toList
    val support =
      List(
        CSourceResources.renderFragments(supportFragments),
        Option
          .when(jsonTypes.nonEmpty)(
            JsonSerialization.renderJsonAdapters(JsonSerialization.collectJsonTypes(jsonTypes, structMap), structMap)
          )
          .getOrElse("")
      ).filter(_.nonEmpty).mkString("\n\n")
    val cName = CGenerationPrompt.sanitizeName(asset.name)
    val params =
      if asset.inputs.isEmpty then "void"
      else asset.inputs.map(port => s"${mapType(port.tpe)} in_${port.name}").mkString(", ")
    val bodyLines = tokens.flatMap {
      case TemplateToken.Literal(value) => appendLiteralLines("&__fm_sb", value)
      case TemplateToken.Escaped(path) =>
        List(s"__fm_sb_append_html_escaped(&__fm_sb, ${renderPath(path)});")
      case TemplateToken.Raw(path) =>
        List(s"__fm_sb_append(&__fm_sb, ${renderPath(path)});")
      case TemplateToken.Json(path) =>
        val tpe = resolvePathType(path, asset.inputs, structMap)
        List(
          "{",
          "  FmArena __fm_json_arena;",
          "  fm_arena_init(&__fm_json_arena);",
          s"  FmValue* __fm_json_value = ${JsonSerialization.jsonBoxFunctionName(tpe)}(&__fm_json_arena, ${renderPath(path)});",
          "  const char* __fm_json_text = fm_json_stringify(__fm_json_value);",
          "  __fm_sb_append(&__fm_sb, __fm_json_text);",
          "  free((void*)__fm_json_text);",
          "  fm_arena_free(&__fm_json_arena);",
          "}"
        )
    }
    CSourceResources.renderTemplate(
      "generated_asset_templated.c.tmpl",
      Map(
        "includeTypes" -> includeTypes,
        "support" -> support,
        "functionName" -> cName,
        "params" -> params,
        "body" -> bodyLines.mkString("\n  ")
      )
    )

  private def parseTemplate(content: String): Either[String, List[TemplateToken]] =
    val tokens = mutable.ListBuffer.empty[TemplateToken]
    var idx = 0
    while idx < content.length do
      val nextDouble = content.indexOf("{{", idx)
      if nextDouble < 0 then
        if idx < content.length then tokens += TemplateToken.Literal(content.substring(idx))
        idx = content.length
      else
        if nextDouble > idx then tokens += TemplateToken.Literal(content.substring(idx, nextDouble))
        if content.startsWith("{{{", nextDouble) then
          val end = content.indexOf("}}}", nextDouble + 3)
          if end < 0 then return Left("Unclosed raw asset placeholder")
          val inner = content.substring(nextDouble + 3, end).trim
          parsePath(inner) match
            case Left(error) => return Left(error)
            case Right(path) => tokens += TemplateToken.Raw(path)
          idx = end + 3
        else
          val end = content.indexOf("}}", nextDouble + 2)
          if end < 0 then return Left("Unclosed asset placeholder")
          val inner = content.substring(nextDouble + 2, end).trim
          if inner.startsWith("json ") then
            parsePath(inner.stripPrefix("json").trim) match
              case Left(error) => return Left(error)
              case Right(path) => tokens += TemplateToken.Json(path)
          else
            parsePath(inner) match
              case Left(error) => return Left(error)
              case Right(path) => tokens += TemplateToken.Escaped(path)
          idx = end + 2
    Right(tokens.toList)

  private val pathPattern = "^[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*$".r

  private def parsePath(text: String): Either[String, List[String]] =
    if text.isEmpty then Left("Empty asset placeholder")
    else if pathPattern.pattern.matcher(text).matches() then Right(text.split('.').toList)
    else Left(s"Invalid asset placeholder path '$text'")

  private def validatePath(
      path: List[String],
      inputs: List[Port],
      structMap: Map[String, StructDef]
  ): Either[String, FormosaType] =
    Either.cond(path.nonEmpty, (), "Asset placeholder path is empty").flatMap { _ =>
      inputs.find(_.name == path.head) match
        case None => Left(s"Unknown asset input '${path.head}'")
        case Some(root) =>
          path.tail.foldLeft[Either[String, FormosaType]](Right(root.tpe)) {
            case (Right(FormosaType.Named(structName)), fieldName) =>
              structMap
                .get(structName)
                .flatMap(_.fields.find(_.name == fieldName).map(_.tpe))
                .toRight(s"Struct '$structName' has no field '$fieldName'")
            case (Right(other), fieldName) =>
              Left(s"Cannot access field '$fieldName' on non-struct type '${other.render}'")
            case (left @ Left(_), _) => left
          }
    }

  private def resolvePathType(path: List[String], inputs: List[Port], structMap: Map[String, StructDef]): FormosaType =
    validatePath(path, inputs, structMap).fold(message => sys.error(message), identity)

  private def renderPath(path: List[String]): String =
    path.tail.foldLeft(s"in_${path.head}")((expr, field) => s"($expr).$field")

  private def appendLiteralLines(builderExpr: String, value: String): List[String] =
    cStringLiteralChunks(value).map(chunk => s"""__fm_sb_append($builderExpr, "$chunk");""")

  private def cStringLiteralChunks(value: String, maxRawBytes: Int = 3000): List[String] =
    if value.isEmpty then Nil
    else
      val bytes = value.getBytes(StandardCharsets.UTF_8)
      bytes.grouped(maxRawBytes).map(chunk => escapeCStringBytes(chunk)).toList

  private def escapeCStringBytes(bytes: Array[Byte]): String =
    bytes
      .map(_ & 0xff)
      .map {
        case 0x08                        => "\\b"
        case 0x09                        => "\\t"
        case 0x0a                        => "\\n"
        case 0x0c                        => "\\f"
        case 0x0d                        => "\\r"
        case 0x22                        => "\\\""
        case 0x5c                        => "\\\\"
        case b if b >= 0x20 && b <= 0x7e => b.toChar.toString
        case b                           => f"\\x$b%02x"
      }
      .mkString


  private def structMap(structs: List[StructDef]): Map[String, StructDef] =
    structs.map(structDef => structDef.name -> structDef).toMap

  private def needsBytesSupport(structs: List[StructDef], extraTypes: Iterable[FormosaType] = Nil): Boolean =
    val allTypes = structs.flatMap(_.fields.map(_.tpe)) ++ extraTypes
    FormosaType.containsBytes(allTypes, structMap(structs))

  private def renderBytesSupport(structs: List[StructDef], extraTypes: Iterable[FormosaType] = Nil): String =
    if !needsBytesSupport(structs, extraTypes) then ""
    else s"""typedef struct {
         |  int64_t len;
         |  uint8_t* data;
         |} $BytesTypeName;
         |
         |static inline bool formosa_bytes_equal($BytesTypeName left, $BytesTypeName right) {
         |  if (left.len != right.len) return false;
         |  if (left.len == 0) return true;
         |  if (left.data == NULL || right.data == NULL) return false;
         |  return memcmp(left.data, right.data, (size_t)left.len) == 0;
         |}""".stripMargin

  /** Renders C typedef definitions for all given structs and fixed-size array wrappers in dependency order. */
  def renderStructTypedefs(structs: List[StructDef], extraTypes: Iterable[FormosaType] = Nil): String =
    val bytesSupport = renderBytesSupport(structs, extraTypes)
    val structByName = structs.map(struct => struct.name -> struct).toMap
    val emittedStructs = mutable.Set.empty[String]
    val visitingStructs = mutable.Set.empty[String]
    val emittedArrays = mutable.Set.empty[FormosaType.Array]
    val typedefs = mutable.ListBuffer.empty[String]

    def renderArrayTypedef(arrayType: FormosaType.Array): String =
      s"""typedef struct {
         |  ${mapType(arrayType.elementType)} data[${arrayType.size}];
         |} ${arrayTypeName(arrayType)};""".stripMargin

    def renderStructTypedef(struct: StructDef): String =
      val fields = struct.fields.map(f => s"${mapType(f.tpe)} ${f.name};").mkString("\n")
      s"""typedef struct {
         |  $fields
         |} ${struct.name};""".stripMargin

    def emitType(tpe: FormosaType): Unit =
      tpe match
        case arrayType: FormosaType.Array =>
          emitType(arrayType.elementType)
          if !emittedArrays.contains(arrayType) then
            emittedArrays += arrayType
            typedefs += renderArrayTypedef(arrayType)
        case FormosaType.Named(name) =>
          structByName.get(name).foreach(emitStruct)
        case _ => ()

    def emitStruct(struct: StructDef): Unit =
      if emittedStructs.contains(struct.name) then ()
      else if visitingStructs.contains(struct.name) then
        sys.error(s"Recursive struct dependency involving '${struct.name}' cannot be emitted as C by-value typedefs")
      else
        visitingStructs += struct.name
        struct.fields.foreach(field => emitType(field.tpe))
        visitingStructs -= struct.name
        emittedStructs += struct.name
        typedefs += renderStructTypedef(struct)

    extraTypes.foreach(emitType)
    structs.foreach(emitStruct)

    List(bytesSupport, typedefs.mkString("\n")).filter(_.nonEmpty).mkString("\n\n")

  /** Generates the shared `types.h` header containing all struct and array typedef definitions. */
  def renderTypesHeader(structs: List[StructDef], extraTypes: Iterable[FormosaType] = Nil): String =
    val typedefs = renderStructTypedefs(structs, extraTypes)
    if typedefs.isEmpty then "#pragma once\n"
    else s"""#pragma once
         |#include <stdbool.h>
         |#include <stddef.h>
         |#include <stdint.h>
         |#include <string.h>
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
    CSourceResources.renderTemplate(
      "generated_main.c.tmpl",
      Map(
        "includeTypes" -> includeTypes,
        "expectedArgc" -> expectedArgc.toString,
        "externs" -> externs,
        "usageArgs" -> usageArgs,
        "inputDecls" -> inputDecls,
        "calls" -> calls,
        "output" -> output
      )
    )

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
    CSourceResources.renderTemplate(
      "generated_flow.c.tmpl",
      Map(
        "includeTypes" -> includeTypes,
        "externs" -> externs,
        "returnType" -> retType,
        "functionName" -> cName,
        "params" -> params,
        "body" -> body
      )
    )

  /** Renders CLI usage placeholders for an ordered structured flow. */
  def renderUsageArgs(flow: OrderedFlow, structNames: Set[String]): String =
    flow.inputs.map(p => s"<${p.name}:${p.tpe.render}>").mkString(" ")

  /** Renders argv parsing declarations for an ordered structured flow's inputs. */
  def renderInputDeclarations(flow: OrderedFlow, structNames: Set[String]): String =
    flow.inputs.zipWithIndex
      .map { case (port, i) =>
        s"${mapType(port.tpe)} in_${port.name} = ${parseArgument(port.tpe, i + 1)};"
      }
      .mkString("\n")

  /** Produces `extern` forward declarations for blocks, builtins, and ordered sub-flows. */
  @targetName("externDeclsOrdered")
  def externDecls(
      calleeNames: List[String],
      blockDefs: Map[String, BlockDef],
      allFlows: Map[String, OrderedFlow],
      structNames: Set[String],
      builtinDefs: Map[String, BuiltinDef],
      generatedDefs: Map[String, GeneratedCallableDef] = Map.empty
  ): String =
    calleeNames
      .flatMap { name =>
        blockDefs
          .get(name)
          .map(block => renderExternDeclaration(structNames, name, block))
          .orElse(builtinDefs.get(name).map(builtin => renderExternDeclaration(structNames, name, builtin)))
          .orElse(generatedDefs.get(name).map(generated => renderExternDeclaration(structNames, name, generated)))
          .orElse(allFlows.get(name).map(subFlow => renderExternDeclaration(structNames, name, subFlow)))
      }
      .mkString("\n")

  /** Renders an `extern` declaration for an ordered structured sub-flow. */
  def renderExternDeclaration(structNames: Set[String], name: String, flow: OrderedFlow): String =
    val params: String = getFlowParams(structNames, flow)
    val retType = mapType(flow.output.tpe)
    val sanitizedName = CGenerationPrompt.sanitizeName(name)
    s"extern $retType $sanitizedName($params);"

  /** Renders C parameters for an ordered structured sub-flow. */
  def getFlowParams(structNames: Set[String], subFlow: OrderedFlow): String =
    subFlow.inputs.map(port => s"${mapType(port.tpe)} in_${port.name}").mkString(", ")

  /** Renders an `extern` declaration for a crystallized block implementation. */
  def renderExternDeclaration(structNames: Set[String], name: String, block: BlockDef): String =
    val params = getBlockParams(block, structNames)
    val retType = mapType(block.output.tpe)
    val sanitizedName = CGenerationPrompt.sanitizeName(name)
    s"extern $retType $sanitizedName($params);"

  /** Renders C parameters for a crystallized block implementation. */
  def getBlockParams(block: BlockDef, structNames: Set[String] = Set.empty): String =
    block.inputs.map(port => s"${mapType(port.tpe)} ${port.name}").mkString(", ")

  /** Renders an `extern` declaration for a runtime-backed builtin implementation. */
  def renderExternDeclaration(structNames: Set[String], name: String, builtin: BuiltinDef): String =
    val params = getBuiltinParams(builtin, structNames)
    val retType = mapType(builtin.output.tpe)
    val sanitizedName = CGenerationPrompt.sanitizeName(name)
    s"extern $retType $sanitizedName($params);"

  /** Renders C parameters for a runtime-backed builtin implementation. */
  def getBuiltinParams(builtin: BuiltinDef, structNames: Set[String] = Set.empty): String =
    builtin.inputs.map(port => s"${mapType(port.tpe)} ${port.name}").mkString(", ")

  /** Renders an `extern` declaration for a deterministic generated callable. */
  def renderExternDeclaration(structNames: Set[String], name: String, generated: GeneratedCallableDef): String =
    val params =
      if generated.inputs.isEmpty then "void"
      else generated.inputs.map(port => s"${mapType(port.tpe)} in_${port.name}").mkString(", ")
    val retType = mapType(generated.output.tpe)
    val sanitizedName = CGenerationPrompt.sanitizeName(name)
    s"extern $retType $sanitizedName($params);"

  /** Renders the C preamble prepended to a block source file (stdint.h, optional string.h, and struct/array typedefs).
    */
  def renderBlockPreamble(stringInclude: String, typeTypedefs: String): String =
    s"#include <stdint.h>\n$stringInclude$typeTypedefs".stripSuffix("\n") + "\n\n"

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
    CSourceResources.renderTemplate(
      "validation_harness.c.tmpl",
      Map(
        "extraIncludes" -> extraIncludes,
        "typeTypedefs" -> typeTypedefs,
        "returnType" -> retType,
        "functionName" -> cName,
        "params" -> params,
        "declarations" -> decl,
        "tests" -> tests,
        "check" -> check
      )
    )

  /** Renders a C call statement. For void functions emits a bare call; otherwise assigns to the provided wire variable
    * name.
    */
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
      case FormosaType.Bytes =>
        sys.error("Internal error: bytes must be rendered through renderValue")
      case other => s"""printf("${getFormat(other)}", $src);"""

    def renderValue(tpe: FormosaType, src: String): List[String] = tpe match
      case FormosaType.Unit =>
        Nil
      case FormosaType.Bytes =>
        List(
          s"""|{
              |  printf("{\"len\": %lld, \"data\": [", (long long)($src).len);
              |  for (int64_t __fm_bytes_idx = 0; __fm_bytes_idx < ($src).len; ++__fm_bytes_idx) {
              |    if (__fm_bytes_idx > 0) printf(", ");
              |    printf("%u", (unsigned int)(unsigned char)($src).data[__fm_bytes_idx]);
              |  }
              |  printf("]}");
              |}""".stripMargin
        )
      case named @ FormosaType.Named(name) if structMap.contains(name) =>
        val sd = structMap(name)
        val prefix = List("""printf("{");""")
        val fieldLines = sd.fields.zipWithIndex.flatMap { case (field, idx) =>
          val sep = if idx == 0 then "" else ", "
          List(s"""printf("$sep\"${field.name}\": ");""") ++ renderValue(field.tpe, s"$src.${field.name}")
        }
        prefix ++ fieldLines ++ List("""printf("}");""")
      case arrayType: FormosaType.Array =>
        val prefix = List("""printf("[");""")
        val itemLines = (0 until arrayType.size).toList.flatMap { idx =>
          val sep = if idx == 0 then "" else ", "
          List(s"""printf("$sep");""") ++ renderValue(arrayType.elementType, s"$src.data[$idx]")
        }
        prefix ++ itemLines ++ List("""printf("]");""")
      case scalar =>
        List(renderScalarValue(scalar, src))

    if outPort.tpe == FormosaType.Unit then return ""
    (renderValue(outPort.tpe, outSrc) :+ """printf("\n");""").mkString("\n")

  /** Returns the nesting depth of an array type so nested wrappers can be emitted inside-out. */
  private def arrayDepth(tpe: FormosaType): Int = tpe match
    case FormosaType.Array(elementType, _) => 1 + arrayDepth(elementType)
    case _                                 => 0

  /** Collects every array wrapper type that must be declared for the provided structs and extra signature types. */
  private def referencedArrayTypes(
      structs: List[StructDef],
      extraTypes: Iterable[FormosaType] = Nil
  ): List[FormosaType.Array] =
    val structFieldTypes = structs.flatMap(_.fields.map(_.tpe))
    FormosaType
      .collectArrayTypes(structFieldTypes ++ extraTypes)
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
