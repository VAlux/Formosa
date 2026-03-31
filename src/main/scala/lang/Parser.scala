package lang

import fastparse.*
import fastparse.NoWhitespace.*
import lang.{BlockDef, Example, Port, ProgramDef}

object Parser:

  private val typeAliasMapping: Map[String, String] = Map(
    "int" -> "i32",
    "long" -> "i64",
    "float" -> "f32",
    "double" -> "f64"
  )

  /** Maps friendly type aliases to WASM scalar types. Raw WASM types pass through unchanged. */
  private def normalizeType(raw: String): String =
    typeAliasMapping.getOrElse(raw.trim, raw.trim)

  private def nl[$: P]: P[Unit] = P(("\r\n" | "\n").rep(1))
  private def ws[$: P]: P[Unit] = P(CharIn(" \t"))
  private def anyLine[$: P]: P[Unit] = P(CharsWhile(_ != '\n', 0) ~ nl)

  /** Alphanumeric identifier including underscore, min 1 char. */
  private def ident[$: P]: P[String] =
    P(CharsWhileIn("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_").!)

  private def typeName[$: P]: P[String] = P(ident.map(normalizeType))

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

  /** Parses `### Flow: Name(params) -> (params)`. */
  private def flowHeading[$: P]: P[(String, List[Port], List[Port])] =
    P(
      "###" ~ ws.rep(1) ~ "Flow:" ~ ws.rep(1) ~ ident ~ ws.rep ~
        portList ~ ws.rep ~ "->" ~ ws.rep ~ portList ~
        CharsWhile(_ != '\n', 0) ~ nl
    )

  /** Matches a single wire bullet: `- A.port -> B.port`. Non-wire bullets are rejected. */
  private def wireLine[$: P]: P[String] =
    P(ws.rep ~ "-" ~ ws.rep ~ CharsWhile(_ != '\n').! ~ nl)
      .map(_.trim)
      .filter(_.contains("->"))

  private def flow[$: P]: P[Flow] =
    P(
      for
        header <- flowHeading
        _ <- nl.rep
        lines <- wireLine.rep
      yield
        val (name, ins, outs) = header
        Flow(name, ins, outs, lines.toList.map(parseWireLine))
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

  private def endpointFromString(endpoint: String): Endpoint =
    endpoint.trim.split("\\.", 2) match
      case Array("IN", port)  => Endpoint.In(port)
      case Array("OUT", port) => Endpoint.Out(port)
      case Array(blk, port)   => Endpoint.Block(blk, port)
      case _ =>
        throw new IllegalArgumentException(
          s"Bad endpoint '$endpoint', expected IN.x, OUT.y, Block.port"
        )

  private def parseWireLine(wl: String): Wire =
    wl.split("->").map(_.trim) match
      case Array(from, to) => Wire(endpointFromString(from), endpointFromString(to))
      case _ =>
        throw new IllegalArgumentException(s"Bad wire '$wl', expected 'A.b -> B.c'")

  /** Parses a Formosa markdown source file into a [[ProgramDef]]. */
  def parseProgramDef(src: String): ProgramDef =
    val normalised = if src.endsWith("\n") then src else src + "\n"
    parse(normalised, p => parser(using p)) match
      case Parsed.Success(value, _) =>
        val (blocks, flows) = value.toList.partitionMap:
          case b: BlockDef => Left(b)
          case f: Flow     => Right(f)
        ProgramDef(blocks, flows)
      case failure: Parsed.Failure =>
        sys.error(failure.trace().longAggregateMsg)
