package lang

import fastparse.*
import fastparse.NoWhitespace.*
import lang.{BlockDef, Example, Port, ProgramDef}

object Parser:
  private def nl[$: P]: P[Unit] = P(("\r\n" | "\n").rep(1))
  private def ws[$: P]: P[Unit] = P(" " | "\t")
  private def dash[$: P]: P[Unit] = P(ws.rep ~ "-" ~ ws.rep)
  private def rest[$: P]: P[String] = P(CharsWhile(_ != '\n').! ~ nl)

  private def headingBlock[$: P]: P[String] =
    P("###" ~ ws.rep ~ "Block:" ~ ws.rep ~ CharsWhile(_ != '\n').! ~ nl)

  private def headingFlow[$: P] =
    P("###" ~ ws.rep ~ "Flow:" ~ ws.rep ~ CharsWhile(_ != '\n').! ~ nl)

  private def ioLine[$: P](kw: String): P[List[Port]] =
    P(dash ~ "**" ~ kw ~ ":**" ~ ws.rep ~ rest).map { line =>
      if line.trim.isEmpty then Nil
      else
        line.split(",").toList.map { entry =>
          val parts = entry.trim.split("\\s+", 2)
          val (n, t) = parts.length match
            case 1 => (parts(0), "i32")
            case _ => (parts(0), parts(1))
          Port(n, t)
        }
    }

  private def description[$: P]: P[String] =
    P((dash ~ "**Description:**" ~ ws.rep ~ rest).rep).map { _.map(_.trim).mkString("\n").trim }

  private def exampleLineToExample(line: String): Example =
    // Format: [1,2] => 3 (both sides are JSON: args array => expected)
    val pieces = line.split("=>").map(_.trim)
    val args = ujson.read(pieces(0)) match
      case arr: ujson.Arr => arr
      case other          => ujson.Arr(other) // allow single value as arg

    val expected = if pieces.length > 1 then ujson.read(pieces(1)) else ujson.Null
    Example(args, expected)

  private def examples[$: P]: P[List[Example]] =
    P(dash ~ (IgnoreCase("**Example:**") ~ ws.rep ~ rest).rep).map(_.toList.map(exampleLineToExample))

  private def wiresHeader[$: P] = P(dash ~ "**Wires:**" ~ ws.rep ~ nl)

  private def wireLine[$: P] =
    P(dash ~ CharsWhile(_ != '\n', min = 1).! ~ nl)
      .map(_.trim)
      .filter(l => l.nonEmpty && !l.startsWith("#"))

  private def endpointFromString(endpoint: String): Endpoint = {
    endpoint.trim.split("\\.", 2) match
      case Array("IN", port)  => Endpoint.In(port)
      case Array("OUT", port) => Endpoint.Out(port)
      case Array(block, port) => Endpoint.Block(block, port)
      case _ => throw new IllegalArgumentException(s"Bad endpoint '$endpoint', expected IN.x, OUT.y, Block.port")
  }

  private def parseWireLine(wireLine: String): Wire = {
    wireLine.split("->").map(_.trim) match
      case Array(from, to) => Wire(endpointFromString(from), endpointFromString(to))
      case _               => throw new IllegalArgumentException(s"Bad wire '$wireLine', expected 'A.b -> B.c'")
  }

  private def block[$: P]: P[BlockDef] =
    P(
      for
        name <- headingBlock
        inputs <- ioLine("Inputs")
        output <- ioLine("Output")
        desc <- description
        ex <- examples
      yield BlockDef(name, inputs, output.head, desc, ex)
    )

  private def flow[$: P]: P[Flow] =
    P(
      for
        name <- headingFlow
        ins <- ioLine("Inputs")
        outs <- ioLine("Outputs")
        _ <- wiresHeader
        lines <- wireLine.rep
      yield Flow(name, ins, outs, lines.toList.map(parseWireLine))
    )

  private def parser[$: P]: P[Seq[Product]] =
    (block | flow).rep()

  def parseProgramDef(src: String): ProgramDef =
    parse(src, p => parser(using p)) match
      case Parsed.Success(value, _) =>
        val (blocks, flows) = value.toList.partitionMap:
          case block: BlockDef => Left(block)
          case flow: Flow      => Right(flow)

        ProgramDef(blocks, flows)
      case failure: Parsed.Failure => sys.error(failure.msg)
