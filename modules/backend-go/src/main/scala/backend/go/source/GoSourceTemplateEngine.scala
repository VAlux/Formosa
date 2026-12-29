package backend.go.source

import _root_.backend.go.FormosaGoTypeMapping.*
import _root_.backend.go.source.serialization.GoJsonSerialization
import _root_.lang.model.GeneratedCallableDef.*
import _root_.lang.model.flow.Flow.StructDef
import _root_.lang.model.flow.OrderedFlow
import _root_.lang.model.*
import lang.source.{SourceTemplateEngine, TemplatePart}

import scala.annotation.targetName
import scala.collection.mutable

object GoSourceTemplateEngine:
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

  /** Renders the Go loader source for a static asset: a zero-argument function that reads the asset content from the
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
    val literal = quoteGoString(asset.content)
    renderGoFile(
      Nil,
      ResourceLoader.renderTemplate(
        "generated_asset.go.tmpl",
        Map("name" -> sanitizeName(asset.name), "params" -> params, "literal" -> literal)
      )
    )

  private def renderTemplatedAsset(asset: Asset, structs: List[StructDef]): String =
    val parts = SourceTemplateEngine.compile(asset, structs) match
      case Right(parts)   => parts
      case Left(problems) => sys.error(problems.head.message)
    val structMap = structs.map(s => s.name -> s).toMap
    val imports = mutable.LinkedHashSet("strings")
    val helpers = mutable.LinkedHashSet.empty[String]
    def escaped(source: String): String =
      imports += "html"
      s"html.EscapeString($source)"
    def write(source: String): String = s"__fm_sb.WriteString($source)"
    val lines = parts.map {
      case TemplatePart.Text(value)                       => write(quoteGoString(value))
      case TemplatePart.Escaped(path, FormosaType.String) => write(escaped(renderPath(path)))
      case TemplatePart.Escaped(path, tpe) =>
        imports += "strconv"
        write(textOf(renderPath(path), tpe))
      case TemplatePart.Link(path) =>
        helpers += LinkHelper
        write(escaped(s"__fm_link(${renderPath(path)})"))
      case TemplatePart.Markup(path, false) => write(renderPath(path))
      case TemplatePart.Markup(path, true) =>
        s"for _, __fm_item := range ${renderPath(path)} { ${write("__fm_item")} }"
      case TemplatePart.Json(path, tpe, inHtml) =>
        imports += "encoding/json"
        helpers += JsonHelper
        val json = s"__fm_json(${copyLists(renderPath(path), tpe, structMap)})"
        write(if inHtml then escaped(json) else json)
    }
    val params = renderGeneratedParams(asset.inputs)
    renderGoFile(
      imports,
      ResourceLoader.renderTemplate(
        "generated_templated_asset.go.tmpl",
        Map("name" -> sanitizeName(asset.name), "params" -> params, "body" -> (helpers.toList ++ lines).mkString("\n  "))
      )
    )

  /** Keeps relative links and known schemes. Anything else, such as `javascript:`, becomes `#`. */
  private val LinkHelper =
    """__fm_link := func(value string) string {
      |    link := strings.TrimSpace(value)
      |    if i := strings.IndexAny(link, ":/?#"); i >= 0 && link[i] == ':' {
      |      switch strings.ToLower(link[:i]) {
      |      case "http", "https", "mailto":
      |      default:
      |        return "#"
      |      }
      |    }
      |    return link
      |  }""".stripMargin

  /** `json.Marshal` also escapes `<`, `>` and `&`, so the result can't close a script element. */
  private val JsonHelper =
    """__fm_json := func(value any) string {
      |    data, _ := json.Marshal(value)
      |    return string(data)
      |  }""".stripMargin

  private def renderGeneratedParams(inputs: List[Port]): String =
    inputs.map(port => s"in_${sanitizeName(port.name)} ${mapType(port.tpe)}").mkString(", ")

  private def renderPath(path: List[String]): String =
    path.tail.foldLeft(s"in_${sanitizeName(path.head)}")((expr, field) => s"$expr.${fieldName(field)}")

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
