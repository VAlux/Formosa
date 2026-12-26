package backend.go.source

import _root_.backend.go.FormosaGoTypeMapping.*
import _root_.backend.go.source.serialization.GoJsonSerialization
import _root_.lang.model.GeneratedCallableDef.*
import _root_.lang.model.flow.Flow.StructDef
import _root_.lang.model.flow.OrderedFlow
import _root_.lang.model.*
import lang.source.SourceTemplateEngine
import lang.source.SourceTemplateEngine.TemplateToken

import java.nio.charset.StandardCharsets
import scala.annotation.targetName
import scala.collection.mutable

object GoSourceTemplateEngine:
  def validateAsset(asset: Asset, structs: List[StructDef]): List[String] =
    SourceTemplateEngine.parseTemplateTokens(asset.content) match
      case Left(message) => List(message)
      case Right(tokens) =>
        val structMap = structs.map(struct => struct.name -> struct).toMap
        tokens.flatMap {
          case TemplateToken.Literal(_)    => Nil
          case TemplateToken.Escaped(path) => SourceTemplateEngine.validateAsset(asset, structMap, path)
          case TemplateToken.Raw(path)     => SourceTemplateEngine.validateAsset(asset, structMap, path)
          case TemplateToken.Json(path) =>
            SourceTemplateEngine.validatePath(path, asset.inputs, structMap)
              .flatMap(tpe => SourceTemplateEngine.validateJsonType(tpe, structMap))
              .left
              .toOption
              .toList
        }

  def renderGeneratedCallable(
      generated: GeneratedCallableDef,
      structs: List[StructDef]
  ): String =
    generated match
      case asset: Asset if asset.templated => renderTemplatedAsset(asset, structs)
      case asset: Asset                    => renderAsset(asset)
      case encoder: DerivedEncoder if encoder.format == DeriveFormat.Json =>
        GoJsonSerialization.renderJsonEncoder(encoder, structs)
      case decoder: DerivedDecoder if decoder.format == DeriveFormat.Json =>
        GoJsonSerialization.renderJsonDecoder(decoder, structs)
      case other =>
        sys.error(s"Unsupported generated derive format '${other.path}'")

  def renderGoFile(imports: Iterable[String], body: String, packageName: String = "main"): String =
    val sortedImports = imports.toList.distinct.sorted
    val importBlock =
      sortedImports match
        case Nil => ""
        case one :: Nil => ResourceLoader.renderTemplate("go_file_single_import.go.tmpl", Map("import" -> one))
        case many =>
          many.map(name => s"""  "$name"""").mkString("import (\n", "\n", "\n)\n\n")

    ResourceLoader.renderTemplate("go_file.go.tmpl",
      Map("packageName" -> packageName, "imports" -> importBlock, "body" -> body.strip))

  /** Renders the Go loader source for an asset block: a zero-argument function that reads the asset content from the
    * file the linker placed alongside the binary and returns it as a string. On read failure the process exits with
    * a fatal message naming the asset.
    */
  def renderAssetLoader(name: String, assetRelativePath: String): String =
    renderGoFile(
      List("fmt", "os", "path/filepath"),
      ResourceLoader.renderTemplate(
        "asset_loader.go.tmpl",
        Map("name" -> sanitizeName(name), "assetPath" -> assetRelativePath)
      )
    )

  private def renderAsset(asset: Asset): String =
    val params = renderGeneratedParams(asset.inputs)
    val literal = goStringLiteral(asset.content)
    renderGoFile(
      Nil,
      ResourceLoader.renderTemplate(
        "generated_asset.go.tmpl",
        Map("name" -> sanitizeName(asset.name), "params" -> params, "literal" -> literal)
      )
    )

  private def renderTemplatedAsset(asset: Asset, structs: List[StructDef]): String =
    val tokens = SourceTemplateEngine.parseTemplateTokens(asset.content).fold(message => sys.error(message), identity)
    val imports = mutable.LinkedHashSet("strings")
    val bodyLines = mutable.ListBuffer.empty[String]
    tokens.foreach {
      case TemplateToken.Literal(value) =>
        if value.nonEmpty then bodyLines += s"__fm_sb.WriteString(${goStringLiteral(value)})"
      case TemplateToken.Escaped(path) =>
        imports += "html"
        bodyLines += s"__fm_sb.WriteString(html.EscapeString(${renderPath(path)}))"
      case TemplateToken.Raw(path) =>
        bodyLines += s"__fm_sb.WriteString(${renderPath(path)})"
      case TemplateToken.Json(path) =>
        imports += "encoding/json"
        val varName = "__fm_json_" + path.mkString("_")
        val structMap = structs.map(s => s.name -> s).toMap
        val tpe = SourceTemplateEngine.validatePath(path, asset.inputs, structMap).fold(sys.error, identity)
        bodyLines += s"$varName, _ := json.Marshal(${copyLists(renderPath(path), tpe, structMap)})"
        bodyLines += s"__fm_sb.Write($varName)"
    }
    val params = renderGeneratedParams(asset.inputs)
    renderGoFile(
      imports,
      ResourceLoader.renderTemplate(
        "generated_templated_asset.go.tmpl",
        Map("name" -> sanitizeName(asset.name), "params" -> params, "body" -> bodyLines.mkString("\n  "))
      )
    )

  private def renderGeneratedParams(inputs: List[Port]): String =
    inputs.map(port => s"in_${sanitizeName(port.name)} ${mapType(port.tpe)}").mkString(", ")

  private def renderPath(path: List[String]): String =
    path.tail.foldLeft(s"in_${sanitizeName(path.head)}")((expr, field) => s"$expr.${fieldName(field)}")

  private def goStringLiteral(value: String): String =
    val bytes = value.getBytes(StandardCharsets.UTF_8)
    if bytes.length <= 3000 then quoteGoString(value)
    else
      bytes
        .grouped(3000)
        .map(chunk => quoteGoString(new String(chunk, StandardCharsets.UTF_8)))
        .mkString("", " +\n    ", "")

  def renderTypeDefinitions(structs: List[StructDef], extraTypes: Iterable[FormosaType] = Nil): String =
    def domains(tpe: FormosaType): List[FormosaType.Finite] = tpe match
      case d: FormosaType.Finite => List(d)
      case FormosaType.Array(elem, _) => domains(elem)
      case FormosaType.ListOf(elem) => domains(elem)
      case _ => Nil
    val enums = (extraTypes.toList ++ structs.flatMap(_.fields.map(_.tpe))).flatMap(domains).distinct
    val declarations = enums.map { domain =>
      val name = enumName(domain)
      val constants = domain.variants.zipWithIndex.map { (v, i) =>
        s"  ${variantName(domain, v)} $name = $i"
      }
      s"type $name int32\nconst (\n${constants.mkString("\n")}\n)"
    }
    (declarations ++ structs.map(renderStructDefinition)).mkString("\n\n")

  def renderTypesFile(structs: List[StructDef], enums: List[FormosaType.Finite] = Nil): String =
    val body = renderTypeDefinitions(structs, enums)
    renderGoFile(
      Nil,
      if body.isBlank then ResourceLoader.load("templates/formosa_unit.go.tmpl")
      else ResourceLoader.renderTemplate("types_file_body.go.tmpl", Map("types" -> body))
    )

  private def renderStructDefinition(struct: StructDef): String =
    val fields =
      if struct.fields.isEmpty then ""
      else
        struct.fields
          .map(field => s"  ${fieldName(field.name)} ${mapType(field.tpe)} ${jsonFieldTag(field.name)}")
          .mkString("\n")
    ResourceLoader.renderTemplate(
      "struct_definition.go.tmpl",
      Map("name" -> sanitizeTypeName(struct.name), "fields" -> fields)
    )

  def renderMain(
      expectedArgc: Int,
      usageArgs: String,
      inputDecls: String,
      calls: String,
      output: String
  ): String =
    val body = ResourceLoader.renderTemplate(
      "main.go.tmpl",
      Map(
        "expectedArgc" -> expectedArgc.toString,
        "usageArgs" -> usageArgs,
        "inputDecls" -> indentBody(inputDecls),
        "calls" -> indentBody(calls),
        "output" -> indentBody(output)
      )
    )
    renderGoFile(List("fmt", "os", "strconv"), body)

  def renderFlow(
      cName: String, retType: String, params: String, calls: String, returnSrc: Option[String],
      packageName: String = "main", imports: Set[String] = Set.empty
  ): String =
    val signature =
      if retType.isBlank then s"func $cName($params)"
      else s"func $cName($params) $retType"
    val body =
      returnSrc match
        case Some(src) if calls.isBlank =>
          ResourceLoader.renderTemplate("flow_return_only.go.tmpl", Map("signature" -> signature, "return" -> src))
        case Some(src) =>
          ResourceLoader.renderTemplate(
            "flow_with_return.go.tmpl",
            Map("signature" -> signature, "calls" -> indentBody(calls), "return" -> src)
          )
        case None =>
          ResourceLoader.renderTemplate("flow_no_return.go.tmpl", Map("signature" -> signature, "calls" -> indentBody(calls)))
    renderGoFile(imports, body, packageName)

  def renderUsageArgs(flow: OrderedFlow, structNames: Set[String]): String =
    flow.inputs.map(p => s"<${p.name}:${p.tpe.render}>").mkString(" ")

  def renderInputDeclarations(flow: OrderedFlow, structNames: Set[String]): String =
    flow.inputs.zipWithIndex
      .map { case (port, i) =>
        val name = s"in_${sanitizeName(port.name)}"
        // Go rejects a local variable that is never read.
        s"$name := ${parseArgument(port.tpe, i + 1)}\n_ = $name"
      }
      .mkString("\n")

  @targetName("callableSignatureParams")
  def getFlowParams(structNames: Set[String], flow: OrderedFlow): String =
    flow.inputs.map(port => s"in_${sanitizeName(port.name)} ${mapType(port.tpe)}").mkString(", ")

  def getBlockParams(block: BlockDef, structNames: Set[String] = Set.empty): String =
    block.inputs.map(port => s"${sanitizeName(port.name)} ${mapType(port.tpe)}").mkString(", ")

  def getBuiltinParams(builtin: BuiltinDef, structNames: Set[String] = Set.empty): String =
    builtin.inputs.map(port => s"${sanitizeName(port.name)} ${mapType(port.tpe)}").mkString(", ")

  def getGeneratedParams(generated: GeneratedCallableDef): String =
    generated.inputs.map(port => s"in_${sanitizeName(port.name)} ${mapType(port.tpe)}").mkString(", ")

  def renderOutputStatement(outPort: Port, outSrc: String, structMap: Map[String, StructDef]): String =
    if outPort.tpe == FormosaType.Unit then return ""
    (renderPrintValue(outPort.tpe, outSrc, structMap) :+ "fmt.Println()").mkString("\n")

  def renderPrintValue(tpe: FormosaType, src: String, structMap: Map[String, StructDef]): List[String] = tpe match
    case FormosaType.Unit => Nil
    case FormosaType.String =>
      List(s"fmt.Print($src)")
    case FormosaType.Bool =>
      List(s"if $src { fmt.Print(1) } else { fmt.Print(0) }")
    case FormosaType.Bytes =>
      List(
        s"""|fmt.Print("{\\"len\\": ", len($src), ", \\"data\\": [")
            |for __fm_i, __fm_b := range $src {
            |  if __fm_i > 0 {
            |    fmt.Print(", ")
            |  }
            |  fmt.Print(__fm_b)
            |}
            |fmt.Print("]}")
            |""".stripMargin
      )
    case FormosaType.Named(name) if structMap.contains(name) =>
      val struct = structMap(name)
      val lines = mutable.ListBuffer("""fmt.Print("{")""")
      struct.fields.zipWithIndex.foreach { case (field, idx) =>
        val sep = if idx == 0 then "" else ", "
        lines += s"""fmt.Print(${quoteGoString(sep + "\"" + field.name + "\": ")})"""
        lines ++= renderPrintValue(field.tpe, s"$src.${fieldName(field.name)}", structMap)
      }
      lines += """fmt.Print("}")"""
      lines.toList
    case arrayType: FormosaType.Array =>
      val lines = mutable.ListBuffer("""fmt.Print("[")""")
      (0 until arrayType.size).foreach { idx =>
        val sep = if idx == 0 then "" else ", "
        lines += s"fmt.Print(${quoteGoString(sep)})"
        lines ++= renderPrintValue(arrayType.elementType, s"$src[$idx]", structMap)
      }
      lines += """fmt.Print("]")"""
      lines.toList
    case FormosaType.ListOf(elementType) =>
      List(
        """fmt.Print("[")""",
        s"for __fm_i, __fm_item := range $src {",
        "  _ = __fm_item",
        "  if __fm_i > 0 {",
        """    fmt.Print(", ")""",
        "  }"
      ) ++ renderPrintValue(elementType, "__fm_item", structMap).map("  " + _) ++ List("}", """fmt.Print("]")""")
    case _ =>
      List(s"fmt.Print($src)")

  def indentBody(code: String, spaces: Int = 2): String =
    val prefix = " " * spaces
    code.linesIterator.map(line => if line.isBlank then line else prefix + line).mkString("\n").stripPrefix(prefix)
