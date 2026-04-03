package lang

import fastparse.*
import fastparse.NoWhitespace.*
import lang.{BlockDef, Example, Port, ProgramDef}

/** Intermediate representation of one assignment line inside a flow body. */
private case class FlowAssignment(result: String, block: String, args: List[String])

/** Flow before port names are resolved from block definitions. */
private case class RawFlow(name: String, inputs: List[Port], output: Port, assignments: List[FlowAssignment])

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
        val values = inner.split(",").map { seg =>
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
    P((block | flow).map(Some(_)) | skipItem.map(_ => None))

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
      varToEndpoint(result) = Endpoint.Block(calleeName, calleeOutputName)

    val outName = raw.output.name
    val outSource = varToEndpoint.getOrElse(
      outName,
      sys.error(s"Output variable '$outName' is never assigned in flow '${raw.name}'")
    )
    wires += Wire(outSource, Endpoint.Out(outName))

    Flow(raw.name, raw.inputs, raw.output, wires.toList)

  /** Parses a Formosa markdown source file into a [[ProgramDef]]. */
  def parseProgramDef(src: String): ProgramDef =
    val normalised = if src.endsWith("\n") then src else src + "\n"
    parse(normalised, p => parser(using p)) match
      case Parsed.Success(value, _) =>
        val blocks = value.collect { case b: BlockDef => b }.toList
        val rawFlows = value.collect { case rf: RawFlow => rf }.toList
        val blockMap = blocks.map(b => b.name -> b).toMap
        // Build flowDefs incrementally so each flow can only reference previously defined flows.
        val flows = rawFlows.foldLeft(List.empty[Flow]) { (acc, raw) =>
          acc :+ desugar(raw, blockMap, acc.map(f => f.name -> f).toMap)
        }
        ProgramDef(blocks, flows)
      case failure: Parsed.Failure =>
        sys.error(failure.trace().longAggregateMsg)
