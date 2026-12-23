package lang.parser

import fastparse.*
import fastparse.NoWhitespace.*
import lang.*
import lang.model.{BlockKind, BlockDef, BuiltinDef, EffectSet, FormosaType, PromptTemplate}
import lang.parser.ParserKit.*
import lang.verification.{Contract, ContractClause, ContractTypeChecker}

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
  private val blocks = ListBuffer.empty[BlockDef]
  private val builtins = ListBuffer.empty[BuiltinDef]
  private val flows = ListBuffer.empty[RawFlow]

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
        blocks.toList,
        builtins.toList,
        flows.toList,
        assets.toList,
        derives.toList,
        sources,
        enums.toList
      )
      Right(imports -> program)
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

  private def generated(name: String): Unit =
    sources = sources.copy(generatedCallables = sources.generatedCallables.updated(name, source(location)))

  private def checked[A](result: Parsed[A], label: String): A = result match
    case Parsed.Success(value, _) => value
    case failure: Parsed.Failure  => sys.error(s"Invalid $label. ${failure.trace().longAggregateMsg}")

  private def portsOnly[$: P] = P(portList ~ End)
  private def structName[$: P] = P(ident ~ End)
  private def field[$: P] = P(ident ~ ws.rep ~ ":" ~ ws.rep ~ typeName ~ End).map(FieldDef(_, _))
  private def effects[$: P] = P(capabilityName.rep(1, sep = ws.rep ~ "," ~ ws.rep) ~ End).map(_.toSet)
  private def signature[$: P] =
    P(ident ~ ws.rep ~ portList ~ ws.rep ~ ("->" ~ ws.rep ~ outputSpec).? ~ End)

  private def declaration(): Unit =
    val start = cursor
    location = start
    val header = lines(start).stripTrailing
    if header.startsWith("#") then sys.error("Markdown headings are unsupported. Use .fz declarations.")
    if header.head.isWhitespace then sys.error("Unexpected indentation. Declarations start in column one.")
    val kind = if header.startsWith("static asset ") then "static asset" else header.takeWhile(_ != ' ')
    val rest = header.drop(kind.length).trim
    cursor += 1
    kind match
      case "enum" =>
        val name = enumIdentifier(rest)
        if FormosaType.scalarTypes.exists(_.render == name) || name == "bytes" then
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
        val name = checked(parse(rest, structName(using _)), "struct name")
        sources = sources.copy(structs = sources.structs.updated(name, source(start)))
        readStruct(name)
      case "block" | "effect" | "flow" | "builtin" | "asset" | "static asset" =>
        val (name, inputs, result) = checked(parse(rest, signature(using _)), s"$kind signature")
        val output = (kind, result) match
          case ("effect", None | Some((None, FormosaType.Unit))) => Port("_", FormosaType.Unit)
          case ("effect", _) => sys.error("An effect can only return unit")
          case ("asset" | "static asset", None) => Port("body", FormosaType.String)
          case (_, Some((label, tpe))) => Port(label.getOrElse(if kind.endsWith("asset") then "body" else name), tpe)
          case _ => sys.error(s"Expected output type for $kind '$name'")
        readCallable(kind, name, inputs, output, result.flatMap(_._1))
      case _ => sys.error(s"Expected a .fz declaration, found '$header'")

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

  private def readStruct(name: String): Unit =
    val fields = ListBuffer.empty[FieldDef]
    while inBody do
      val line = indented(cursor, 2).stripTrailing
      line match
        case "" => ()
        case l if l.startsWith("//") => ()
        case derivePattern(format, encoder, decoder) if fields.isEmpty =>
          val derive = RawDeriveDef(name, format, encoder, Option(decoder))
          derives += derive
          derive.generatedNames.foreach(generated)
        case l if l.startsWith("@derives") => sys.error("Invalid derives directive. Place @derives before fields.")
        case _ => fields += checked(parse(line, field(using _)), "struct field")
      cursor += 1
    if fields.isEmpty then sys.error(s"Expected fields for struct '$name'")
    structs += StructDef(name, fields.toList)

  private case class Metadata(
      declared: Option[EffectSet],
      mime: Option[String],
      directory: Option[String],
      contract: Contract,
      flowClauses: List[RawClause]
  )

  private val contractPattern = """@(requires|ensures|invariant|decreases|proof)\b(.*)""".r

  private def readMetadata(
      kind: String,
      name: String,
      inputs: List[Port],
      output: Port,
      outputLabel: Option[String]
  ): Metadata =
    val requires = ListBuffer.empty[ContractClause]
    val ensures = ListBuffer.empty[ContractClause]
    val flowClauses = ListBuffer.empty[RawClause]
    val literal = kind == "static asset"
    val asset = kind.endsWith("asset")
    var declared = Option.empty[EffectSet]
    var mime = Option.empty[String]
    var directory = Option.empty[String]
    var metadata = true
    while inBody && metadata do
      val line = indented(cursor, 2, literal).stripTrailing
      line match
        case "" => ()
        case contractPattern(directive, rest) =>
          if kind != "flow" && kind != "block" then sys.error(s"$kind '$name' cannot declare contracts")
          if rest.isEmpty || !rest.head.isWhitespace then sys.error(s"Expected an expression after @$directive")
          val text = rest.trim
          val ref = source(cursor).copy(column = Some(3 + line.length - text.length))
          if directive == "ensures" then
            outputLabel.filter(label => label != "result" && inputs.exists(_.name == label)).foreach { label =>
              throw ContractTypeChecker.Error(s"Output label '$label' conflicts with an input name", ref)
            }
          if kind == "flow" then flowClauses += RawClause(directive, text, ref)
          else if directive == "requires" then requires += ContractTypeChecker.check(text, ref, inputs, None)
          else if directive == "ensures" then
            ensures += ContractTypeChecker.check(text, ref, inputs, Some(output.tpe), outputLabel = outputLabel)
          else sys.error(s"@$directive is only supported on flows")
        case s"@effects $names" =>
          val values = checked(parse(names.trim, effects(using _)), "effects")
          declared = Some(declared.getOrElse(Set.empty) ++ values)
        case s"@content-type $value" if asset =>
          if mime.isDefined then sys.error(s"$kind '$name' declares '@content-type' more than once")
          mime = Some(value.trim)
        case s"@path $value" if asset =>
          if directory.isDefined then sys.error(s"$kind '$name' declares '@path' more than once")
          directory = Some(value.trim)
        case l if l.startsWith("//") && kind == "flow" => ()
        case l if l.startsWith("@") && !literal => sys.error(s"Unexpected directive '$line'")
        case _ => metadata = false
      if metadata then cursor += 1

    Metadata(declared, mime, directory, Contract(requires.toList, ensures.toList), flowClauses.toList)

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
      if kind != "block" && kind != "flow" then sys.error(s"$kind '$name' cannot define tests")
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
        TestParser.parseTestBody(owner, label, FlowLine.joinLiterals(statements.toVector))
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
      inputs: List[Port],
      output: Port,
      outputLabel: Option[String]
  ): Unit =
    val header = source(location)
    val literal = kind == "static asset"
    val asset = kind.endsWith("asset")
    val Metadata(declared, mime, directory, contract, clauses) = readMetadata(kind, name, inputs, output, outputLabel)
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
            .copy(tests = tests, clauses = clauses, outputLabel = outputLabel)
        }
      case "builtin" =>
        sources = sources.copy(builtins = sources.builtins.updated(name, header))
        val values = declared.getOrElse(sys.error(s"Builtin '$name' must declare @effects"))
        builtins += BuiltinDef(name, inputs, output, description, BuiltinParser.runtimeFamilyFor(name, values), values)
      case _ =>
        sources = sources.copy(blocks = sources.blocks.updated(name, header))
        val blockKind =
          if asset then AssetParser.kind(name, inputs, output, mime, directory, literal, body.toList)
          else BlockKind.Function
        val prompt = if literal then "" else description
        val template =
          try PromptTemplate.parse(prompt)
          catch
            case e: RuntimeException => sys.error(s"$kind '$name' has invalid prompt interpolation: ${e.getMessage}")
        blocks += BlockDef(
          name,
          inputs,
          output,
          prompt,
          tests,
          template,
          isEffect = kind == "effect",
          declaredEffects = declared,
          kind = blockKind,
          contract = contract
        )
