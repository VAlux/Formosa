package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.*
import lang.model.{StaticAssetDef, BuiltinDef, ConstantDef, EffectSet, FormosaType}
import lang.model.flow.FlowLiteral
import lang.parser.ParserKit.*
import lang.verification.ContractTypeChecker

import scala.collection.mutable.ListBuffer
import scala.util.control.NonFatal

/** Reads declarations once, retaining the original line numbers even when stripping structural indentation. */
private[parser] final class SourceReader(src: String, path: String):
  private val lines = src.linesIterator.toVector
  private var cursor = 0
  private var location = 0
  private var sources = ProgramSources.empty
  private val assets = ListBuffer.empty[RawAssetDef]
  private val derives = ListBuffer.empty[RawDeriveDef]
  private val enums = ListBuffer.empty[FormosaType.Finite]
  private val structs = ListBuffer.empty[StructDef]
  private val constants = ListBuffer.empty[ConstantDef]
  private val staticAssets = ListBuffer.empty[StaticAssetDef]
  private val builtins = ListBuffer.empty[BuiltinDef]
  private val flows = ListBuffer.empty[RawFlow]
  private val hidden = scala.collection.mutable.Set.empty[String]
  private var module = Option.empty[ModuleHeader]

  private def source(i: Int): SourceRef = SourceRef(path, i + 1, snippet = lines.lift(i))
  private def skipTrivia(): Unit =
    while cursor < lines.size && (lines(cursor).isBlank || lines(cursor).startsWith("//")) do cursor += 1

  def read(): Result[(List[ImportDirective], RawProgramDef)] =
    try
      val imports = prelude()
      while cursor < lines.size do
        declaration()
        skipTrivia()
      val program = RawProgramDef(
        structs.toList,
        staticAssets.toList,
        builtins.toList,
        flows.toList,
        assets.toList,
        derives.toList,
        sources,
        enums.toList,
        constants.toList
      )
      val file = RawFile(path, module, ModuleNames.declared(program, hidden.toSet))
      Right(imports -> module.fold(program)(m => ModuleNames.qualify(program, m.name)).copy(files = List(file)))
    catch
      case error: ContractTypeChecker.Error =>
        Result.failure(DiagnosticDomain.parsing, error.message, Some(error.source))
      case NonFatal(error) =>
        val message = Option(error.getMessage).getOrElse(error.getClass.getSimpleName)
        Left(DiagnosticReport.one(Diagnostic(DiagnosticDomain.parsing, message, Some(source(location)))))

  private val assetPattern = raw"@asset\s+(\S+)\s+as\s+([A-Za-z_][A-Za-z0-9_]*)(\(.*\))?".r
  private val derivePattern =
    raw"@derives\s+([A-Za-z_][A-Za-z0-9_]*)\s+as\s+([A-Za-z_][A-Za-z0-9_]*)(?:\s*,\s*([A-Za-z_][A-Za-z0-9_]*))?".r

  def prelude(importsOnly: Boolean = false): List[ImportDirective] =
    val imports = ListBuffer.empty[ImportDirective]
    skipTrivia()
    while cursor < lines.size && lines(cursor).startsWith("@") do
      location = cursor
      val line = lines(cursor).trim
      line match
        case s"@import $target" if target.trim.nonEmpty =>
          if !importsOnly && !target.trim.endsWith(".fz") then sys.error(Parser.extensionError(target.trim))
          imports += ImportDirective(target.trim, source(cursor))
        case s"@module $name" if name.trim.nonEmpty =>
          if !importsOnly then
            if module.isDefined then sys.error("A file can have only one '@module'")
            module = Some(ModuleHeader(moduleName(name.trim), source(cursor)))
        case assetPattern(file, name, params) =>
          if !importsOnly then
            val ports = Option(params).map(p => checked(parse(p, portsOnly(using _)), "asset parameter list"))
            assets += RawAssetDef(name, file, ports.getOrElse(Nil), ports.isDefined)
            generated(name)
        case _ if importsOnly => return imports.toList
        case _ if line.startsWith("@asset") => sys.error("Invalid asset directive. Expected '@asset <path> as <name>'")
        case _ if line.startsWith("@derives") => sys.error("'@derives' may only appear inside a struct declaration")
        case _ => sys.error(s"Invalid prelude directive '$line'")
      cursor += 1
      skipTrivia()
    imports.toList

  /** The name also starts Go identifiers, so it can't contain an underscore or look like a type. */
  private def moduleName(name: String): String =
    if !name.matches("[a-z][a-zA-Z0-9]*") then
      sys.error(s"Invalid module name '$name'. Use letters and digits, starting with a lowercase letter")
    if reservedConstants(name) || FormosaType.scalarTypes.exists(_.render == name) ||
        Set("bytes", "list", "formosa")(name)
    then sys.error(s"'$name' has another meaning in Formosa. Use a plural such as 'strings' as a module name")
    name

  private def generated(name: String): Unit =
    sources = sources.copy(generatedCallables = sources.generatedCallables.updated(name, source(location)))

  private def checked[A](result: Parsed[A], label: String): A = result match
    case Parsed.Success(value, _) => value
    case failure: Parsed.Failure  => sys.error(s"Invalid $label. ${failure.trace().longAggregateMsg}")

  private def portsOnly[$: P] = P(portList ~ End)
  private def structName[$: P] = P(ident ~ typeParams.?.map(_.getOrElse(Nil)) ~ End)
  private def field[$: P] = P(ident ~ ws.rep ~ ":" ~ ws.rep ~ typeName ~ End).map(FieldDef(_, _))
  private def constant[$: P]: P[(String, FlowLiteral)] =
    P(ident ~ ws.rep ~ "=" ~ ws.rep ~ (boolLiteral | numberLiteral | stringLiteral.map(FlowLiteral.Str(_))) ~ End)
  private def effects[$: P] = P(capabilityName.rep(1, sep = ws.rep ~ "," ~ ws.rep) ~ End).map(_.toSet)
  private def signature[$: P] =
    P(ident ~ typeParams.?.map(_.getOrElse(Nil)) ~ ws.rep ~ portList ~ ws.rep ~ ("->" ~ ws.rep ~ outputSpec).? ~ End)

  private def declaration(): Unit =
    val start = cursor
    location = start
    val line = lines(start).stripTrailing
    val hide = line.startsWith("private ")
    val header = if hide then line.stripPrefix("private ").trim else line
    if header.startsWith("#") then sys.error("Markdown headings are unsupported. Use .fz declarations.")
    if line.head.isWhitespace then sys.error("Unexpected indentation. Declarations start in column one.")
    if hide && !header.startsWith("flow ") then sys.error("Only a flow can be private")
    val kind = if header.startsWith("static asset ") then "static asset" else header.takeWhile(_ != ' ')
    val rest = header.drop(kind.length).trim
    cursor += 1
    kind match
      case "const" =>
        val label = "constant. Expected 'const Name = value' with a number, string, true or false"
        val (name, value) = checked(parse(rest, constant(using _)), label)
        if !name.matches("[a-zA-Z_][a-zA-Z_0-9]*") || name == "_" || reservedConstants(name) then
          sys.error(s"Invalid constant name '$name'")
        constants += ConstantDef(name, value, source(start))
      case "enum" =>
        val name = enumIdentifier(rest)
        if FormosaType.builtinNames(name) then
          sys.error(s"Enum '$name' conflicts with a builtin type")
        sources = sources.copy(enums = sources.enums.updated(name, source(start)))
        val variants = scala.collection.mutable.LinkedHashSet.empty[String]
        while inBody do
          val line = indented(cursor, 2).stripTrailing
          if line.nonEmpty && !line.startsWith("//") then
            if !variants.add(enumIdentifier(line)) then sys.error(s"Duplicate variant '$name.$line'")
          cursor += 1
        if variants.isEmpty then sys.error(s"Enum '$name' requires at least one variant")
        enums += FormosaType.Finite(name, variants.toVector)
      case "struct" =>
        val (name, params) = checked(parse(rest, structName(using _)), "struct name")
        checkParams(params)
        if FormosaType.builtinNames(name) then sys.error(s"Struct '$name' conflicts with a builtin type")
        sources = sources.copy(structs = sources.structs.updated(name, source(start)))
        readStruct(name, params)
      case "block" | "effect" =>
        sys.error(s"Unsupported '$kind' declaration. Use a flow with an executable body and optional @effects.")
      case "asset" =>
        val (name, params, inputs, result) = checked(parse(rest, signature(using _)), "asset signature")
        if params.nonEmpty then sys.error(onlyGeneric)
        if result.exists((_, tpe) => tpe != FormosaType.Html) then
          sys.error(s"Asset '$name' is a template and gives html. Use 'static asset' for other literal content")
        readTemplate(name, inputs)
      case "flow" | "builtin" | "static asset" =>
        val (name, params, inputs, result) = checked(parse(rest, signature(using _)), s"$kind signature")
        if params.nonEmpty && kind != "flow" then sys.error(onlyGeneric)
        if params.nonEmpty && name.equalsIgnoreCase("Main") then sys.error("Main can't have type parameters")
        checkParams(params)
        val output = (kind, result) match
          case ("static asset", None) => Port("body", FormosaType.String)
          case (_, Some((label, tpe))) => Port(label.getOrElse(if kind == "static asset" then "body" else name), tpe)
          case _ => sys.error(s"Expected output type for $kind '$name'")
        if hide then
          if name.equalsIgnoreCase("Main") then sys.error("'Main' starts the program and can't be private")
          hidden += name
        readCallable(kind, name, params, inputs, output, result.flatMap(_._1))
      case _ => sys.error(s"Expected a .fz declaration, found '$header'")

  /** Words with a meaning in expressions or contracts. */
  private val reservedConstants = Set(
    "true", "false", "unit", "and", "or", "not", "implies", "if", "then", "else", "do", "loop", "match", "yield",
    "recur", "in", "with", "result"
  )

  private def inBody: Boolean =
    cursor < lines.size && (lines(cursor).isBlank || lines(cursor).head.isWhitespace)

  private def indented(i: Int, width: Int, literal: Boolean = false): String =
    location = i
    val line = lines(i)
    if line.isBlank then line.drop(width)
    else
      if !line.startsWith(" " * width) then sys.error(s"Expected indentation of $width spaces")
      val text = line.drop(width)
      if !literal && text.takeWhile(_.isWhitespace).contains('\t') then sys.error("Use spaces for indentation")
      text

  private def enumIdentifier(text: String): String =
    if !text.matches("[a-zA-Z_][a-zA-Z_0-9]*") || Set("true", "false", "unit", "and", "or", "not")(text) then
      sys.error(s"Invalid enum identifier '$text'")
    text

  private val onlyGeneric = "Only a flow or struct can have type parameters"

  private def checkParams(params: List[String]): Unit =
    params.find(!_.head.isUpper).foreach { name =>
      sys.error(s"Type parameter '$name' must start with a capital letter")
    }
    params.diff(params.distinct).headOption.foreach(name => sys.error(s"Type parameter '$name' appears more than once"))

  private def readStruct(name: String, params: List[String]): Unit =
    val fields = ListBuffer.empty[FieldDef]
    while inBody do
      val line = indented(cursor, 2).stripTrailing
      line match
        case "" => ()
        case l if l.startsWith("//") => ()
        case derivePattern(format, _, _) if params.nonEmpty => sys.error(s"A generic struct can't derive $format")
        case derivePattern(format, encoder, decoder) if fields.isEmpty =>
          val derive = RawDeriveDef(name, format, encoder, Option(decoder))
          derives += derive
          derive.generatedNames.foreach(generated)
        case l if l.startsWith("@derives") => sys.error("Invalid derives directive. Place @derives before fields.")
        case _ => fields += checked(parse(line, field(using _)), "struct field")
      cursor += 1
    if fields.isEmpty then sys.error(s"Expected fields for struct '$name'")
    structs += StructDef(name, fields.toList, params)

  /** Reads the literal body of an inline template. Its problems are reported later, once all structs are known. */
  private def readTemplate(name: String, inputs: List[Port]): Unit =
    val header = location
    generated(name)
    while inBody && lines(cursor).isBlank do cursor += 1
    val start = cursor
    val body = ListBuffer.empty[String]
    while inBody do
      body += indented(cursor, 2, literal = true)
      cursor += 1
    val content = body.reverse.dropWhile(_.isBlank).reverse.mkString("\n")
    if content.isEmpty then
      location = header
      sys.error(s"Asset '$name' needs content, indented by two spaces")
    location = start
    if content.startsWith("@content-type ") then
      sys.error("A template is always HTML and has no directives. Use 'static asset' for other literal content")
    sources = sources.copy(contents = sources.contents.updated(name, SourceRef(path, start + 1, Some(3))))
    assets += RawAssetDef(name, "inline", inputs, templated = true, content = Some(content))

  private case class Metadata(
      declared: Option[EffectSet],
      mime: Option[String],
      clauses: List[RawClause]
  )

  private val contractPattern = """@(requires|ensures|invariant|decreases|proof)\b(.*)""".r

  private def readMetadata(
      kind: String,
      name: String,
      inputs: List[Port],
      outputLabel: Option[String]
  ): Metadata =
    val clauses = ListBuffer.empty[RawClause]
    val literal = kind == "static asset"
    var declared = Option.empty[EffectSet]
    var mime = Option.empty[String]
    var metadata = true
    while inBody && metadata do
      val line = indented(cursor, 2, literal).stripTrailing
      line match
        case "" => ()
        case contractPattern(directive, rest) =>
          if kind != "flow" then sys.error(s"$kind '$name' cannot declare contracts")
          if rest.isEmpty || !rest.head.isWhitespace then sys.error(s"Expected an expression after @$directive")
          val text = rest.trim
          val ref = source(cursor).copy(column = Some(3 + line.length - text.length))
          if directive == "ensures" then
            outputLabel.filter(label => label != "result" && inputs.exists(_.name == label)).foreach { label =>
              throw ContractTypeChecker.Error(s"Output label '$label' conflicts with an input name", ref)
            }
          clauses += RawClause(directive, text, ref)
        case s"@effects $names" =>
          if literal then sys.error(s"Static asset '$name' cannot declare @effects")
          val values = checked(parse(names.trim, effects(using _)), "effects")
          declared = Some(declared.getOrElse(Set.empty) ++ values)
        case s"@content-type $value" if literal =>
          if mime.isDefined then sys.error(s"$kind '$name' declares '@content-type' more than once")
          mime = Some(value.trim)
        case l if l.startsWith("//") && kind == "flow" => ()
        case l if l.startsWith("@") && !literal => sys.error(s"Unexpected directive '$line'")
        case _ => metadata = false
      if metadata then cursor += 1

    Metadata(declared, mime, clauses.toList)

  private def atTest: Boolean =
    lines(cursor).stripTrailing match
      case "  test" => true
      case s"  test $label" =>
        // A flow binding named test remains an ordinary assignment.
        !label.trim.startsWith("=") && !label.trim.startsWith(":=")
      case _ => false

  private def readTests(kind: String, name: String): List[CallableTest] =
    val tests = ListBuffer.empty[CallableTest]
    while inBody do
      location = cursor
      if kind != "flow" then sys.error(s"$kind '$name' cannot define tests")
      val label = lines(cursor).stripPrefix("  test").trim
      if label.isEmpty then sys.error("Expected a test name")
      sources = sources.copy(tests = sources.tests.updated(name -> label, source(cursor)))
      cursor += 1
      val first = cursor
      val statements = ListBuffer.empty[String]
      while inBody && !atTest do
        val line = lines(cursor)
        statements += (if line.trim.startsWith("//") then "" else indented(cursor, 4))
        cursor += 1
      if statements.forall(_.isBlank) then sys.error(s"Expected a body for test '$label'")
      val owner = s"${kind.capitalize} '$name'"
      tests += CallableTest(label, located(first) {
        val text = FlowLine.joinLiterals(statements.toVector)
        TestParser.parseTestBody(owner, label, text, i => Some(source(first + i)))
      })

    tests.toList

  private def located[A](start: Int)(parseBody: => A): A =
    location = start
    try parseBody
    catch
      case e: FlowSyntaxError =>
        location = start + e.line - 1
        throw e

  private def readCallable(
      kind: String,
      name: String,
      params: List[String],
      inputs: List[Port],
      output: Port,
      outputLabel: Option[String]
  ): Unit =
    val header = source(location)
    val literal = kind == "static asset"
    val Metadata(declared, mime, clauses) = readMetadata(kind, name, inputs, outputLabel)
    val bodyStart = cursor
    val body = ListBuffer.empty[String]
    while inBody && (literal || !atTest) do
      val line = indented(cursor, 2, literal)
      if !literal && line.startsWith("@") then sys.error("Metadata must precede the body")
      body += (if kind == "flow" && line.trim.startsWith("//") then "" else line)
      cursor += 1
    val tests = readTests(kind, name)

    location = header.line - 1
    if body.isEmpty && tests.isEmpty && declared.isEmpty && kind != "builtin" then
      sys.error(s"Expected an indented body for $kind '$name'")
    def description = body.iterator.map(_.trim).filter(_.nonEmpty).mkString(" ")
    kind match
      case "flow" =>
        sources = sources.copy(flows = sources.flows.updated(name, header))
        flows += located(bodyStart) {
          val text = FlowLine.joinLiterals(body.toVector).mkString("\n")
          FlowBodyParser.parse(name, inputs, output, text, declared, i => Some(source(bodyStart + i)))
            .copy(tests = tests, clauses = clauses, outputLabel = outputLabel, params = params)
        }
      case "builtin" =>
        sources = sources.copy(builtins = sources.builtins.updated(name, header))
        // The runtime knows a builtin by its full name.
        val full = module.fold(name)(m => s"${m.name}.$name")
        val values = BuiltinParser.effectsFor(full, inputs, output, declared)
        builtins += BuiltinDef(name, inputs, output, description, BuiltinParser.runtimeFamilyFor(full, values), values)
      case "static asset" =>
        sources = sources.copy(staticAssets = sources.staticAssets.updated(name, header))
        sources = sources.copy(contents = sources.contents.updated(name, SourceRef(path, bodyStart + 1, Some(3))))
        val target = AssetParser.content(name, inputs, output, mime, body.toList)
        staticAssets += StaticAssetDef(name, output, target)
