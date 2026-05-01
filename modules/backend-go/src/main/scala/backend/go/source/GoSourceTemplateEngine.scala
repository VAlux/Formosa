package backend.go.source

import _root_.backend.go.FormosaGoTypeMapping.*
import _root_.lang.model.GeneratedCallableDef.*
import _root_.lang.model.flow.Flow.StructDef
import _root_.lang.model.flow.OrderedFlow
import _root_.lang.model.{BlockDef, BuiltinDef, DeriveFormat, FormosaType, GeneratedCallableDef, Port}
import _root_.backend.go.source.serialization.GoJsonSerialization

import java.nio.charset.StandardCharsets
import scala.annotation.targetName
import scala.collection.mutable

object GoSourceTemplateEngine:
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
              .flatMap(tpe =>
                Either.cond(
                  tpe == FormosaType.String,
                  (),
                  s"Asset '${asset.name}' placeholder '${path.mkString(".")}' must be string, got '${tpe.render}'"
                )
              )
              .left
              .toOption
              .toList
          case TemplateToken.Raw(path) =>
            validatePath(path, asset.inputs, structMap)
              .flatMap(tpe =>
                Either.cond(
                  tpe == FormosaType.String,
                  (),
                  s"Asset '${asset.name}' raw placeholder '${path.mkString(".")}' must be string, got '${tpe.render}'"
                )
              )
              .left
              .toOption
              .toList
          case TemplateToken.Json(path) =>
            validatePath(path, asset.inputs, structMap)
              .flatMap(tpe => GoJsonSerialization.validateJsonType(tpe, structMap))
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
        GoJsonSerialization.renderJsonEncoder(encoder)
      case decoder: DerivedDecoder if decoder.format == DeriveFormat.Json =>
        GoJsonSerialization.renderJsonDecoder(decoder, structs)
      case other =>
        sys.error(s"Unsupported generated derive format '${other.path}'")

  def renderGoFile(imports: Iterable[String], body: String): String =
    val sortedImports = imports.toList.distinct.sorted
    val importBlock =
      sortedImports match
        case Nil => ""
        case one :: Nil =>
          s"""import "$one"
             |
             |""".stripMargin
        case many =>
          many.map(name => s"""  "$name"""").mkString("import (\n", "\n", "\n)\n\n")
    s"""|package main
        |
        |$importBlock${body.strip}
        |""".stripMargin

  private def renderAsset(asset: Asset): String =
    val params = renderGeneratedParams(asset.inputs)
    val literal = goStringLiteral(asset.content)
    renderGoFile(
      Nil,
      s"""|func ${sanitizeName(asset.name)}($params) string {
          |  return $literal
          |}""".stripMargin
    )

  private def renderTemplatedAsset(asset: Asset, structs: List[StructDef]): String =
    val tokens = parseTemplate(asset.content).fold(message => sys.error(message), identity)
    val structMap = structs.map(struct => struct.name -> struct).toMap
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
        bodyLines += s"$varName, _ := json.Marshal(${renderPath(path)})"
        bodyLines += s"__fm_sb.Write($varName)"
    }
    val params = renderGeneratedParams(asset.inputs)
    renderGoFile(
      imports,
      s"""|func ${sanitizeName(asset.name)}($params) string {
          |  var __fm_sb strings.Builder
          |  ${bodyLines.mkString("\n  ")}
          |  return __fm_sb.String()
          |}""".stripMargin
    )

  private def renderGeneratedParams(inputs: List[Port]): String =
    inputs.map(port => s"in_${sanitizeName(port.name)} ${mapType(port.tpe)}").mkString(", ")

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
            case (Right(FormosaType.Named(structName)), field) =>
              structMap
                .get(structName)
                .flatMap(_.fields.find(_.name == field).map(_.tpe))
                .toRight(s"Struct '$structName' has no field '$field'")
            case (Right(other), field) =>
              Left(s"Cannot access field '$field' on non-struct type '${other.render}'")
            case (left @ Left(_), _) => left
          }
    }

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
    structs.map(renderStructDefinition).mkString("\n\n")

  def renderTypesFile(structs: List[StructDef]): String =
    val body = renderTypeDefinitions(structs)
    renderGoFile(Nil, if body.isBlank then "func formosaUnit() {}" else body + "\n\nfunc formosaUnit() {}")

  private def renderStructDefinition(struct: StructDef): String =
    val fields =
      if struct.fields.isEmpty then ""
      else
        struct.fields
          .map(field => s"  ${fieldName(field.name)} ${mapType(field.tpe)} ${jsonFieldTag(field.name)}")
          .mkString("\n")
    s"""|type ${sanitizeTypeName(struct.name)} struct {
        |$fields
        |}""".stripMargin

  def renderMain(
      expectedArgc: Int,
      usageArgs: String,
      inputDecls: String,
      calls: String,
      output: String
  ): String =
    val body =
      s"""|func main() {
          |  if len(os.Args) != $expectedArgc {
          |    fmt.Fprintf(os.Stderr, "usage: %s $usageArgs\\n", os.Args[0])
          |    os.Exit(1)
          |  }
          |  ${indentBody(inputDecls)}
          |  ${indentBody(calls)}
          |  ${indentBody(output)}
          |}
          |
          |func formosaParseInt32Arg(idx int) int32 {
          |  value, err := strconv.ParseInt(os.Args[idx], 10, 32)
          |  if err != nil {
          |    return 0
          |  }
          |  return int32(value)
          |}
          |
          |func formosaParseInt64Arg(idx int) int64 {
          |  value, err := strconv.ParseInt(os.Args[idx], 10, 64)
          |  if err != nil {
          |    return 0
          |  }
          |  return value
          |}
          |
          |func formosaParseFloat32Arg(idx int) float32 {
          |  value, err := strconv.ParseFloat(os.Args[idx], 32)
          |  if err != nil {
          |    return 0
          |  }
          |  return float32(value)
          |}
          |
          |func formosaParseFloat64Arg(idx int) float64 {
          |  value, err := strconv.ParseFloat(os.Args[idx], 64)
          |  if err != nil {
          |    return 0
          |  }
          |  return value
          |}
          |
          |func formosaParseBoolArg(idx int) bool {
          |  if value, err := strconv.ParseBool(os.Args[idx]); err == nil {
          |    return value
          |  }
          |  numeric, err := strconv.ParseInt(os.Args[idx], 10, 64)
          |  return err == nil && numeric != 0
          |}
          |""".stripMargin
    renderGoFile(List("fmt", "os", "strconv"), body)

  def renderFlow(cName: String, retType: String, params: String, calls: String, returnSrc: Option[String]): String =
    val signature =
      if retType.isBlank then s"func $cName($params)"
      else s"func $cName($params) $retType"
    val body =
      returnSrc match
        case Some(src) if calls.isBlank =>
          s"""|$signature {
              |  return $src
              |}""".stripMargin
        case Some(src) =>
          s"""|$signature {
              |  ${indentBody(calls)}
              |  return $src
              |}""".stripMargin
        case None =>
          s"""|$signature {
              |  ${indentBody(calls)}
              |}""".stripMargin
    renderGoFile(Nil, body)

  def renderUsageArgs(flow: OrderedFlow, structNames: Set[String]): String =
    flow.inputs.map(p => s"<${p.name}:${p.tpe.render}>").mkString(" ")

  def renderInputDeclarations(flow: OrderedFlow, structNames: Set[String]): String =
    flow.inputs.zipWithIndex
      .map { case (port, i) =>
        s"in_${sanitizeName(port.name)} := ${parseArgument(port.tpe, i + 1)}"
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
    case _ =>
      List(s"fmt.Print($src)")

  def indentBody(code: String, spaces: Int = 2): String =
    val prefix = " " * spaces
    code.linesIterator.map(line => if line.isBlank then line else prefix + line).mkString("\n").stripPrefix(prefix)
