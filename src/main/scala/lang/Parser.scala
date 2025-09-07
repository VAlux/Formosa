package lang

import fastparse.*
import fastparse.NoWhitespace.*
import lang.{BlockDef, Example, Port, ProgramDef}

object Parser:
  private def nl[$: P]: P[Unit] = P(("\r\n" | "\n").rep(1))
  private def ws[$: P]: P[Unit] = P(" " | "\t")
  private def rest[$: P]: P[String] = P(CharsWhile(_ != '\n').! ~ nl)

  private def heading[$: P]: P[String] =
    P("###" ~ ws.rep ~ "Block:" ~ ws.rep ~ CharsWhile(_ != '\n').! ~ nl)

  private def ioLine[$: P](kw: String): P[List[Port]] =
    P("**" ~ kw ~ ":**" ~ ws.rep ~ rest).map { line =>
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
    P(("**Description:**" ~ ws.rep ~ rest).rep).map { _.map(_.trim).mkString("\n").trim }

  private def exampleLineToExample(line: String): Example =
    // Format: [1,2] => 3 (both sides are JSON: args array => expected)
    val pieces = line.split("=>").map(_.trim)
    val args = ujson.read(pieces(0)) match
      case arr: ujson.Arr => arr
      case other          => ujson.Arr(other) // allow single value as arg

    val expected = if pieces.length > 1 then ujson.read(pieces(1)) else ujson.Null
    Example(args, expected)

  private def examples[$: P]: P[List[Example]] =
    P((IgnoreCase("**Example:**") ~ ws.rep ~ rest).rep).map(_.toList.map(exampleLineToExample))

  private def block[$: P]: P[BlockDef] =
    P(
      for
        name <- heading
        inputs <- ioLine("Inputs")
        output <- ioLine("Output")
        desc <- description
        ex <- examples
      yield BlockDef(name, inputs, output.head, desc, ex)
    )

  private def parser[$: P]: P[ProgramDef] = P(block.rep()).map(blocks => ProgramDef(blocks.toList))

  def parseProgramDef(src: String): ProgramDef =
    parse(src, p => parser(using p)) match
      case Parsed.Success(b, _) => b
      case f: Parsed.Failure    => sys.error(f.msg)
