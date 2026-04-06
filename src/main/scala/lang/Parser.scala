package lang

import fastparse.*
import fastparse.NoWhitespace.*
import lang.{BlockDef, Example, FieldDef, Port, ProgramDef, StructDef}

/** Intermediate representation of one assignment line inside a flow body. */
private case class FlowAssignment(result: String, block: String, args: List[String])

/** Flow before port names are resolved from block definitions. */
private[lang] case class RawFlow(name: String, inputs: List[Port], output: Port, assignments: List[FlowAssignment])

/** Unvalidated, undesugared contents of a single parsed file. */
private[lang] case class RawProgramDef(structs: List[StructDef], blocks: List[BlockDef], rawFlows: List[RawFlow])

object Parser:

  private def nl[$: P]: P[Unit] = P(("\r\n" | "\n").rep(1))
  private def ws[$: P]: P[Unit] = P(CharIn(" \t"))
  private def anyLine[$: P]: P[Unit] = P(CharsWhile(_ != '\n', 0) ~ nl)

  /** Alphanumeric identifier including underscore, min 1 char. */
  private def ident[$: P]: P[String] =
    P(CharsWhileIn("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_").!)

  private def typeName[$: P]: P[String] = P(ident)

  /** Parses a single typed port parameter: `name: type`. */
  private def portParam[$: P]: P[Port] =
    P(ident ~ ws.rep ~ ":" ~ ws.rep ~ typeName).map(Port(_, _))

  /** Parses a parenthesised port list: `(a: int, b: int)` or `()`. */
  private def portList[$: P]: P[List[Port]] =
    P(
      "(" ~ ws.rep ~
        (portParam ~ (ws.rep ~ "," ~ ws.rep ~ portParam).rep).?.map {
          case None            => Nil
          case Some((h, tail)) => h :: tail.toList
        } ~
        ws.rep ~ ")"
    )

  /** Parses a comma-separated list of identifiers inside parens: `(a, b, c)` or `()`. */
  private def argList[$: P]: P[List[String]] =
    P(
      "(" ~ ws.rep ~
        (ident ~ (ws.rep ~ "," ~ ws.rep ~ ident).rep).?.map {
          case None            => Nil
          case Some((h, tail)) => h :: tail.toList
        } ~
        ws.rep ~ ")"
    )

  /** Parses the return type after `->`. Accepts either an explicit `name: type` form or a bare `type`, returning
    * `(Some(name), tpe)` or `(None, tpe)` respectively. When the name is absent the block name is used as the output
    * port name.
    */
  private def outputSpec[$: P]: P[(Option[String], String)] =
    P((ident ~ ws.rep ~ ":" ~ ws.rep ~ typeName).map((n, t) => (Some(n), t)) | typeName.map(t => (None, t)))

  /** Splits `s` on commas that are at brace/bracket depth 0, allowing JSON objects as argument values. */
  private def splitTopLevel(input: String): Array[String] =
    val result = collection.mutable.ArrayBuffer[String]()
    var depth = 0
    var start = 0
    var i = 0
    while i < input.length do
      input(i) match
        case '{' | '[' => depth += 1
        case '}' | ']' => depth -= 1
        case ',' if depth == 0 =>
          result += input.substring(start, i)
          start = i + 1
        case _ =>
      i += 1
    result += input.substring(start)
    result.toArray

  /** Parses `## Struct: Name` heading. */
  private def structHeading[$: P]: P[String] =
    P("##" ~ ws.rep(1) ~ "Struct:" ~ ws.rep(1) ~ ident ~ CharsWhile(_ != '\n', 0) ~ nl)

  /** Parses a single struct field bullet: `- fieldName: type`. */
  private def structField[$: P]: P[FieldDef] =
    P(ws.rep ~ "-" ~ ws.rep(1) ~ ident ~ ws.rep ~ ":" ~ ws.rep ~ typeName ~ CharsWhile(_ != '\n', 0) ~ nl)
      .map(FieldDef(_, _))

  /** Parses a complete struct declaration: heading + one or more field bullets. */
  private def structDecl[$: P]: P[StructDef] =
    P(structHeading ~ structField.rep(1)).map((name, fields) => StructDef(name, fields.toList))

  /** Parses `### Effect: name(params)`. Output port is always Port("_", "unit"). */
  private def effectHeading[$: P]: P[(String, List[Port])] =
    P(
      "###" ~ ws.rep(1) ~ "Effect:" ~ ws.rep(1) ~ ident ~ ws.rep ~
        portList ~
        CharsWhile(_ != '\n', 0) ~ nl
    )

  /** Parses `### blockName(params) -> [name:]type`. */
  private def blockHeading[$: P]: P[(String, List[Port], Port)] =
    P(
      "###" ~ ws.rep(1) ~ !("Flow:") ~ ident ~ ws.rep ~
        portList ~ ws.rep ~ "->" ~ ws.rep ~ outputSpec ~
        CharsWhile(_ != '\n', 0) ~ nl
    ).map { case (name, inputs, (optOutName, tpe)) =>
      (name, inputs, Port(optOutName.getOrElse(name), tpe))
    }

  /** Matches a single non-blank, non-heading, non-bullet line. Used to collect the free-prose description that follows
    * a block heading.
    */
  private def descLine[$: P]: P[String] =
    P(!("###") ~ !("\n") ~ !(ws.rep ~ "-") ~ CharsWhile(_ != '\n').! ~ nl)
      .map(_.trim)
      .filter(_.nonEmpty)

  private def descOrBlank[$: P]: P[Option[String]] =
    P(descLine.map(Some(_)) | nl.map(_ => None))

  /** Collects the block description: all prose lines and blank lines up to the first bullet item or heading. Blank
    * lines between paragraphs are kept as word separators so multi-paragraph descriptions are joined into one string.
    */
  private def descriptionParagraph[$: P]: P[String] =
    P(descOrBlank.rep.map(_.toList.flatten.mkString(" ").trim))

  /** Matches a raw example line of the form `- blockName(a=val, b=val) == expected`. Lines without `==` are rejected so
    * wire lines inside flows are never captured.
    */
  private def exampleRawLine[$: P]: P[String] =
    P(ws.rep ~ "-" ~ ws.rep ~ CharsWhile(_ != '\n').! ~ nl).filter(_.contains("=="))

  /** Extracts positional arg values from a named-arg call expression. `add(a=40, b=2)` → `Arr(40, 2)`. The arg names
    * are parsed but discarded; values are kept in declaration order.
    */
  private def namedArgsToArr(callPart: String): ujson.Arr =
    val open = callPart.indexOf('(')
    val close = callPart.lastIndexOf(')')
    if open < 0 || close <= open then ujson.Arr()
    else
      val inner = callPart.substring(open + 1, close).trim
      if inner.isEmpty then ujson.Arr()
      else
        val values = splitTopLevel(inner).map { seg =>
          val eq = seg.indexOf('=')
          if eq >= 0 then ujson.read(seg.substring(eq + 1).trim)
          else ujson.read(seg.trim)
        }
        ujson.Arr(values*)

  private def exampleFromLine(line: String): Example =
    val Array(call, expected) = line.split("==", 2).map(_.trim)
    Example(namedArgsToArr(call), ujson.read(expected))

  private def examples[$: P]: P[List[Example]] =
    P(exampleRawLine.rep.map(_.toList.map(exampleFromLine)))

  private def block[$: P]: P[BlockDef] =
    P(
      for
        header <- blockHeading
        desc <- descriptionParagraph
        exs <- examples
      yield
        val (name, inputs, output) = header
        BlockDef(name, inputs, output, desc, exs)
    )

  private def effect[$: P]: P[BlockDef] =
    P(
      for
        header <- effectHeading
        desc   <- descriptionParagraph
        _      <- examples
      yield
        val (name, inputs) = header
        BlockDef(name, inputs, Port("_", "unit"), desc, Nil)
    )

  /** Parses `### Flow: Name(params) -> [name:]type`. */
  private def flowHeading[$: P]: P[(String, List[Port], Port)] =
    P(
      "###" ~ ws.rep(1) ~ "Flow:" ~ ws.rep(1) ~ ident ~ ws.rep ~
        portList ~ ws.rep ~ "->" ~ ws.rep ~ outputSpec ~
        CharsWhile(_ != '\n', 0) ~ nl
    ).map { case (name, inputs, (optOutName, tpe)) => (name, inputs, Port(optOutName.getOrElse(name), tpe)) }

  /** Parses a single assignment line: `[- ]result = block(arg1, arg2, ...)`. The leading `- ` bullet is optional.
    */
  private def assignmentLine[$: P]: P[FlowAssignment] =
    P(
      ws.rep ~ ("-" ~ ws.rep).? ~ ident ~ ws.rep ~ "=" ~ ws.rep ~ ident ~ ws.rep ~ argList ~
        CharsWhile(_ != '\n', 0) ~ nl
    ).map { case (result, block, args) => FlowAssignment(result, block, args) }

  /** Skips a single non-heading, non-assignment line inside a flow body. Allows optional free-prose descriptions
    * between the flow heading and the wire assignments.
    */
  private def flowDescLine[$: P]: P[Unit] =
    P(!("###") ~ !(ws.rep ~ ident ~ ws.rep ~ "=") ~ !(ws.rep ~ "-" ~ ws.rep ~ ident ~ ws.rep ~ "=") ~ anyLine)

  private def flow[$: P]: P[RawFlow] =
    P(
      for
        header <- flowHeading
        _ <- flowDescLine.rep
        assignments <- assignmentLine.rep
      yield
        val (name, ins, out) = header
        RawFlow(name, ins, out, assignments.toList)
    )

  /** Tolerant skip: consumes one item that is not a block or flow heading. Handles HR separators (`---`), blank lines,
    * and any other content line.
    */
  private def skipItem[$: P]: P[Unit] =
    P("---" ~ CharsWhile(_ != '\n', 0) ~ nl | nl | anyLine)

  private def topLevel[$: P]: P[Option[Product]] =
    P((structDecl | effect | block | flow).map(Some(_)) | skipItem.map(_ => None))

  private def parser[$: P]: P[Seq[Product]] =
    P(topLevel.rep.map(_.flatten))

  /** Converts a [[RawFlow]] into a [[Flow]] by resolving positional args to named ports using block definitions.
    *
    * Each assignment `result = calleeName(arg1, arg2, ...)` maps positional args to the callee's declared input ports
    * (block or non-Main flow), then wires each source variable to the corresponding callee input endpoint. The final
    * output variable is wired to `OUT`. Flows are resolved against `flowDefs`, which contains only flows defined
    * earlier in the file — forward references and self-recursion are impossible by construction.
    */
  private def desugar(raw: RawFlow, blockDefs: Map[String, BlockDef], flowDefs: Map[String, Flow]): Flow =
    val varToEndpoint = collection.mutable.Map[String, Endpoint]()
    raw.inputs.foreach(p => varToEndpoint(p.name) = Endpoint.In(p.name))

    val wires = collection.mutable.ListBuffer[Wire]()

    for FlowAssignment(result, calleeName, args) <- raw.assignments do
      if calleeName.equalsIgnoreCase("Main") then sys.error(s"Flow 'Main' cannot be called from flow '${raw.name}'")

      val (calleeInputs, calleeOutputName) = blockDefs.get(calleeName) match
        case Some(bd) => (bd.inputs, bd.output.name)
        case None =>
          flowDefs.get(calleeName) match
            case Some(f) => (f.inputs, f.output.name)
            case None    => sys.error(s"Unknown block or flow '$calleeName' referenced in flow '${raw.name}'")

      args.zipWithIndex.foreach { case (arg, i) =>
        val portName = calleeInputs
          .lift(i)
          .map(_.name)
          .getOrElse(
            sys.error(s"'$calleeName' has no input at position $i (in flow '${raw.name}')")
          )
        val source = varToEndpoint.getOrElse(
          arg,
          sys.error(s"Undefined variable '$arg' in flow '${raw.name}'")
        )
        wires += Wire(source, Endpoint.Block(calleeName, portName))
      }

      val isUnitCallee = blockDefs.get(calleeName).exists(_.output.tpe == "unit") ||
                         flowDefs.get(calleeName).exists(_.output.tpe == "unit")

      // Zero-input effect callees produce no wires at all (no inputs, no output), so we add
      // a sentinel wire to ensure the callee appears in getCalleeNames and the topo sort.
      if calleeInputs.isEmpty && isUnitCallee then
        wires += Wire(Endpoint.In("_"), Endpoint.Block(calleeName, "_"))

      if !isUnitCallee then
        varToEndpoint(result) = Endpoint.Block(calleeName, calleeOutputName)

    if raw.output.tpe != "unit" then
      val outName = raw.output.name
      val outSource = varToEndpoint.getOrElse(
        outName,
        sys.error(s"Output variable '$outName' is never assigned in flow '${raw.name}'")
      )
      wires += Wire(outSource, Endpoint.Out(outName))

    Flow(raw.name, raw.inputs, raw.output, wires.toList)

  private val scalarTypes = Set("int", "long", "float", "double", "string", "bool", "unit")

  private def isKnownType(t: String, structNames: Set[String]): Boolean =
    scalarTypes.contains(t) || structNames.contains(t)

  /** Extracts `@import` paths declared at the top of the source (before any `##`/`###` definitions).
    * Blank lines between directives are tolerated; scanning stops at the first non-blank, non-import line.
    */
  def extractImportPaths(src: String): List[String] =
    src.linesIterator
      .dropWhile(_.isBlank)
      .takeWhile(l => l.isBlank || l.trim.startsWith("@import"))
      .collect { case l if l.trim.startsWith("@import") => l.trim.stripPrefix("@import").trim }
      .toList

  /** Parses `src` into a [[RawProgramDef]] (no desugaring or type-validation) and also returns any
    * `@import` paths declared at the top of the file.
    */
  private[lang] def parseRaw(src: String): (List[String], RawProgramDef) =
    val normalised = if src.endsWith("\n") then src else src + "\n"
    parse(normalised, p => parser(using p)) match
      case Parsed.Success(value, _) =>
        val structs  = value.collect { case s: StructDef => s }.toList
        val blocks   = value.collect { case b: BlockDef  => b }.toList
        val rawFlows = value.collect { case rf: RawFlow  => rf }.toList
        (extractImportPaths(src), RawProgramDef(structs, blocks, rawFlows))
      case failure: Parsed.Failure =>
        sys.error(failure.trace().longAggregateMsg)

  /** Validates and desugars a [[RawProgramDef]] into a [[ProgramDef]].
    *
    * Called once on the fully-merged raw data so that cross-file references (blocks and flows
    * from imported files) are in scope during flow desugaring.
    */
  private[lang] def buildProgramDef(raw: RawProgramDef): ProgramDef =
    val RawProgramDef(structs, blocks, rawFlows) = raw

    // Validate struct field types in declaration order (no forward refs inside structs).
    structs.foldLeft(Set.empty[String]) { (knownSoFar, s) =>
      s.fields.foreach { f =>
        if !isKnownType(f.tpe, knownSoFar) then
          sys.error(s"Unknown type '${f.tpe}' in struct '${s.name}.${f.name}'")
      }
      knownSoFar + s.name
    }

    val structNames = structs.map(_.name).toSet

    // Validate block port types.
    blocks.foreach { b =>
      b.inputs.foreach { p =>
        if p.tpe == "unit" then
          sys.error(s"'unit' is not a valid input type in block '${b.name}.${p.name}'")
        if !isKnownType(p.tpe, structNames) then
          sys.error(s"Unknown type '${p.tpe}' in block '${b.name}'")
      }
      if !isKnownType(b.output.tpe, structNames) then
        sys.error(s"Unknown type '${b.output.tpe}' in block '${b.name}'")
    }

    val blockMap = blocks.map(b => b.name -> b).toMap
    // Build flowDefs incrementally so each flow can only reference previously defined flows.
    val flows = rawFlows.foldLeft(List.empty[Flow]) { (acc, raw) =>
      acc :+ desugar(raw, blockMap, acc.map(f => f.name -> f).toMap)
    }

    // Validate flow port types.
    flows.foreach { f =>
      f.inputs.foreach { p =>
        if p.tpe == "unit" then
          sys.error(s"'unit' is not a valid input type in flow '${f.name}.${p.name}'")
        if !isKnownType(p.tpe, structNames) then
          sys.error(s"Unknown type '${p.tpe}' in flow '${f.name}'")
      }
      List(f.output).foreach { p =>
        if !isKnownType(p.tpe, structNames) then
          sys.error(s"Unknown type '${p.tpe}' in flow '${f.name}'")
      }
    }

    ProgramDef(structs, blocks, flows)

  /** Parses a Formosa markdown source file into a [[ProgramDef]]. */
  def parseProgramDef(src: String): ProgramDef =
    val (_, raw) = parseRaw(src)
    buildProgramDef(raw)
