package lang

import fastparse.*
import fastparse.NoWhitespace.*

/** Parsed source expression used in flow assignments before typed/source AST construction. */
private sealed trait RawFlowExpr

private object RawFlowExpr:
  final case class Var(name: String) extends RawFlowExpr
  final case class Literal(value: FlowLiteral) extends RawFlowExpr
  final case class Call(callee: String, args: List[RawFlowExpr]) extends RawFlowExpr
  final case class Field(target: RawFlowExpr, name: String) extends RawFlowExpr
  final case class StructLiteral(fields: List[(String, RawFlowExpr)]) extends RawFlowExpr
  /** Source array literal before contextual type inference has assigned a concrete fixed-size array type. */
  final case class ArrayLiteral(items: List[RawFlowExpr]) extends RawFlowExpr
  /** Source postfix indexing operation before it is lowered into the typed flow AST. */
  final case class Index(target: RawFlowExpr, index: RawFlowExpr) extends RawFlowExpr
  final case class Do(region: RawFlowRegion) extends RawFlowExpr
  final case class IfThenElse(cond: RawFlowExpr, thenBranch: RawFlowExpr, elseBranch: RawFlowExpr) extends RawFlowExpr
  final case class Yield(expr: RawFlowExpr) extends RawFlowExpr
  final case class Recur(args: List[RawFlowExpr]) extends RawFlowExpr
  final case class Loop(bindings: List[(String, RawFlowExpr)], body: RawFlowRegion) extends RawFlowExpr

private sealed trait RawFlowStmt

private object RawFlowStmt:
  final case class Let(result: String, expr: RawFlowExpr) extends RawFlowStmt
  final case class Discard(expr: RawFlowExpr) extends RawFlowStmt

private case class RawFlowRegion(statements: List[RawFlowStmt], result: RawFlowExpr)

/** Parsed flow assignment before typed/source AST construction. */
private case class FlowAssignment(result: String, expr: RawFlowExpr)

private sealed trait RawFlowSurfaceStmt

private object RawFlowSurfaceStmt:
  final case class Bind(result: String, expr: RawFlowExpr, isMutableDecl: Boolean = false, isReassign: Boolean = false)
      extends RawFlowSurfaceStmt
  final case class While(cond: RawFlowExpr, body: List[RawFlowSurfaceStmt]) extends RawFlowSurfaceStmt

private case class RawCallableMeta(
    declaredEffects: Option[EffectSet] = None,
    exactEffects: Boolean = false,
    provider: Option[String] = None
)

/** Parsed legacy/source-compatible flow before normalization. */
private[lang] case class RawFlow(
    name: String,
    inputs: List[Port],
    output: Port,
    surfaceStatements: List[RawFlowSurfaceStmt],
    declaredEffects: Option[EffectSet] = None,
    exactEffects: Boolean = false
)

/** Unvalidated, undesugared contents of a single parsed file. */
private[lang] case class RawProgramDef(
    structs: List[StructDef],
    blocks: List[BlockDef],
    builtins: List[BuiltinDef],
    rawFlows: List[RawFlow]
)

object Parser:

  private def callIdFor(flowName: String, idx: Int, calleeName: String): CallId =
    CallId(s"$flowName#${idx + 1}:$calleeName")

  private def nl[$: P]: P[Unit] = P(("\r\n" | "\n").rep(1))
  private def ws[$: P]: P[Unit] = P(CharIn(" \t"))
  private def anyLine[$: P]: P[Unit] = P(CharsWhile(_ != '\n', 0) ~ nl)

  /** Alphanumeric identifier including underscore, min 1 char. */
  private def ident[$: P]: P[String] =
    P(CharsWhileIn("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_").!)

  /** Parses any source type expression, including recursive array syntax like `[int: 16]`. */
  private def typeName[$: P]: P[FormosaType] = P(arrayType | ident.map(toNamedOrScalarType))

  /** Maps source type tokens to builtin semantic types, falling back to named program-defined types. */
  private def toNamedOrScalarType(name: String): FormosaType = name match
    case "int"    => FormosaType.Int32
    case "long"   => FormosaType.Int64
    case "float"  => FormosaType.Float32
    case "double" => FormosaType.Float64
    case "string" => FormosaType.String
    case "bool"   => FormosaType.Bool
    case "unit"   => FormosaType.Unit
    case other    => FormosaType.Named(other)

  /** Parses the fixed-size array type syntax `[elementType: size]`. */
  private def arrayType[$: P]: P[FormosaType] =
    P("[" ~ ws.rep ~ typeName ~ ws.rep ~ ":" ~ ws.rep ~ CharIn("0-9").rep(1).!.map(_.toInt) ~ ws.rep ~ "]")
      .map(FormosaType.Array(_, _))

  private def capabilityName[$: P]: P[String] =
    P((ident ~ ("." ~ ident).rep).!).map(_.trim)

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

  private def stringLiteral[$: P]: P[String] =
    P(
      "\"" ~/ (
        (CharsWhile(c => c != '"' && c != '\\').!).map(identity[String]) |
          ("\\" ~ AnyChar.!).map {
            case "\"" => "\""
            case "\\" => "\\"
            case "n"  => "\n"
            case "t"  => "\t"
            case other => s"\\$other"
          }
      ).rep.map(_.mkString) ~ "\""
    )

  private def boolLiteral[$: P]: P[FlowLiteral] =
    P("true".!.map(_ => FlowLiteral.Bool(true)) | "false".!.map(_ => FlowLiteral.Bool(false)))

  private def unitLiteral[$: P]: P[FlowLiteral] =
    P("unit".!.map(_ => FlowLiteral.Unit))

  private def numberLiteral[$: P]: P[FlowLiteral] =
    P(("-".? ~ CharIn("0-9").rep(1) ~ ("." ~ CharIn("0-9").rep(1)).?).!).map { raw =>
      if raw.contains(".") then FlowLiteral.Float64(raw.toDouble)
      else
        val value = raw.toLong
        if value.isValidInt then FlowLiteral.Int32(value.toInt) else FlowLiteral.Int64(value)
    }

  private def callExpr[$: P]: P[RawFlowExpr] =
    P(ident ~ ws.rep ~ exprList).map(RawFlowExpr.Call(_, _))

  private def varExpr[$: P]: P[RawFlowExpr] =
    P(ident).map(RawFlowExpr.Var.apply)

  private def structLiteralField[$: P]: P[(String, RawFlowExpr)] =
    P(ident ~ ws.rep ~ "=" ~ ws.rep ~ flowExpr)

  private def loopBinding[$: P]: P[(String, RawFlowExpr)] =
    P(ident ~ ws.rep ~ "=" ~ ws.rep ~ flowExpr)

  private def structLiteralExpr[$: P]: P[RawFlowExpr] =
    P(
      "{" ~ ws.rep ~
        structLiteralField.rep(sep = ws.rep ~ "," ~ ws.rep).map(_.toList) ~
        ws.rep ~ "}"
    ).map(RawFlowExpr.StructLiteral.apply)

  /** Parses a source array literal. The concrete array type is inferred later from context or element values. */
  private def arrayLiteralExpr[$: P]: P[RawFlowExpr] =
    P(
      "[" ~ ws.rep ~
        (flowExpr ~ (ws.rep ~ "," ~ ws.rep ~ flowExpr).rep).?.map {
          case None            => Nil
          case Some((h, tail)) => h :: tail.toList
        } ~
        ws.rep ~ "]"
    ).map(RawFlowExpr.ArrayLiteral.apply)

  private def parenExpr[$: P]: P[RawFlowExpr] =
    P("(" ~ ws.rep ~ flowExpr ~ ws.rep ~ ")")

  private def primaryExpr[$: P]: P[RawFlowExpr] =
    P(
      callExpr |
        boolLiteral.map(RawFlowExpr.Literal.apply) |
        unitLiteral.map(RawFlowExpr.Literal.apply) |
        numberLiteral.map(RawFlowExpr.Literal.apply) |
        stringLiteral.map(s => RawFlowExpr.Literal(FlowLiteral.Str(s))) |
        structLiteralExpr |
        arrayLiteralExpr |
        parenExpr |
        varExpr
    )

  private def ifExpr[$: P]: P[RawFlowExpr] =
    P(
      "if" ~ ws.rep(1) ~ flowExpr ~ ws.rep(1) ~
        "then" ~ ws.rep(1) ~ flowExpr ~ ws.rep(1) ~
        "else" ~ ws.rep(1) ~ flowExpr
    ).map(RawFlowExpr.IfThenElse(_, _, _))

  private def yieldExpr[$: P]: P[RawFlowExpr] =
    P("yield" ~ ws.rep(1) ~ flowExpr).map(RawFlowExpr.Yield.apply)

  private def recurExpr[$: P]: P[RawFlowExpr] =
    P("recur" ~ ws.rep ~ exprList).map(RawFlowExpr.Recur.apply)

  private sealed trait RawPostfix
  private object RawPostfix:
    final case class Field(name: String) extends RawPostfix
    final case class Index(expr: RawFlowExpr) extends RawPostfix

  /** Parses left-associative field access and zero-based indexing chains such as `state.items[0].x`. */
  private def postfixExpr[$: P]: P[RawFlowExpr] =
    P(primaryExpr ~ ((ws.rep ~ "." ~ ws.rep ~ ident).map(RawPostfix.Field.apply) | (ws.rep ~ "[" ~ ws.rep ~ flowExpr ~ ws.rep ~ "]").map(RawPostfix.Index.apply)).rep)
      .map { case (base, postfixes) =>
        postfixes.foldLeft(base) {
          case (target, RawPostfix.Field(fieldName)) => RawFlowExpr.Field(target, fieldName)
          case (target, RawPostfix.Index(indexExpr)) => RawFlowExpr.Index(target, indexExpr)
        }
      }

  private def flowExpr[$: P]: P[RawFlowExpr] =
    P(yieldExpr | recurExpr | ifExpr | postfixExpr)

  private def inlineFlowExpr[$: P]: P[RawFlowExpr] =
    P(flowExpr ~ End)

  private def loopHeaderExpr[$: P]: P[List[(String, RawFlowExpr)]] =
    P(
      "loop" ~ ws.rep ~ "(" ~ ws.rep ~
        loopBinding.rep(sep = ws.rep ~ "," ~ ws.rep).map(_.toList) ~
        ws.rep ~ ")" ~ ws.rep ~ ":" ~ End
    )

  /** Parses a comma-separated list of flow expressions inside parens: `(a, 1, add(b, 2))` or `()`. */
  private def exprList[$: P]: P[List[RawFlowExpr]] =
    P(
      "(" ~ ws.rep ~
        (flowExpr ~ (ws.rep ~ "," ~ ws.rep ~ flowExpr).rep).?.map {
          case None            => Nil
          case Some((h, tail)) => h :: tail.toList
        } ~
        ws.rep ~ ")"
    )

  /** Parses the return type after `->`. Accepts either an explicit `name: type` form or a bare `type`, returning
    * `(Some(name), tpe)` or `(None, tpe)` respectively. When the name is absent the block name is used as the output
    * port name.
    */
  private def outputSpec[$: P]: P[(Option[String], FormosaType)] =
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
        portList ~ (ws.rep ~ "->" ~ ws.rep ~ "unit").? ~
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

  /** Parses `### Builtin: name(params) -> [name:]type`. */
  private def builtinHeading[$: P]: P[(String, List[Port], Port)] =
    P(
      "###" ~ ws.rep(1) ~ "Builtin:" ~ ws.rep(1) ~ ident ~ ws.rep ~
        portList ~ ws.rep ~ "->" ~ ws.rep ~ outputSpec ~
        CharsWhile(_ != '\n', 0) ~ nl
    ).map { case (name, inputs, (optOutName, tpe)) =>
      (name, inputs, Port(optOutName.getOrElse(name), tpe))
    }

  /** Matches a single description line for a block/effect/builtin section.
    *
    * This intentionally accepts prose bullet lines so instruction lists remain part of the parsed description and
    * therefore affect crystallization digests. Only example bullets of the form `- ... == ...` are excluded here and
    * captured by [[exampleRawLine]] instead.
    */
  private def descLine[$: P]: P[String] =
    P(!("###") ~ !("@") ~ !("\n") ~ CharsWhile(_ != '\n').! ~ nl)
      .map(_.trim)
      .filter(line => !(line.startsWith("-") && line.contains("==")))
      .filter(_.nonEmpty)

  /** Accepts either a captured description line or a blank separator line inside a description paragraph. */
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

  private def metadataEffects[$: P]: P[RawCallableMeta] =
    P(
      "@effects" ~ ws.rep(1) ~
        capabilityName.rep(1, sep = ws.rep ~ "," ~ ws.rep).map(values => RawCallableMeta(declaredEffects = Some(values.toSet))) ~
        nl
    )

  private def metadataExactEffects[$: P]: P[RawCallableMeta] =
    P(
      "@effects!" ~ ws.rep(1) ~
        capabilityName.rep(1, sep = ws.rep ~ "," ~ ws.rep).map(values =>
          RawCallableMeta(declaredEffects = Some(values.toSet), exactEffects = true)
        ) ~
        nl
    )

  private def metadataProvider[$: P]: P[RawCallableMeta] =
    P("@provider" ~ ws.rep(1) ~ CharsWhile(_ != '\n').!.map(_.trim) ~ nl)
      .map(value => RawCallableMeta(provider = Some(value)))

  private def mergeMeta(left: RawCallableMeta, right: RawCallableMeta): RawCallableMeta =
    RawCallableMeta(
      declaredEffects = (left.declaredEffects.toList ++ right.declaredEffects.toList).reduceOption(_ ++ _),
      exactEffects = left.exactEffects || right.exactEffects,
      provider = right.provider.orElse(left.provider)
    )

  private def callableMetadata[$: P]: P[RawCallableMeta] =
    P((metadataExactEffects | metadataEffects | metadataProvider).rep.map(_.foldLeft(RawCallableMeta())(mergeMeta)))

  private def block[$: P]: P[BlockDef] =
    P(
      for
        header <- blockHeading
        meta <- callableMetadata
        desc <- descriptionParagraph
        exs <- examples
      yield
        val (name, inputs, output) = header
        BlockDef(name, inputs, output, desc, exs, declaredEffects = meta.declaredEffects, exactEffects = meta.exactEffects)
    )

  private def effect[$: P]: P[BlockDef] =
    P(
      for
        header <- effectHeading
        meta <- callableMetadata
        desc <- descriptionParagraph
        _ <- examples
      yield
        val (name, inputs) = header
        BlockDef(
          name,
          inputs,
          Port("_", FormosaType.Unit),
          desc,
          Nil,
          isEffect = true,
          declaredEffects = meta.declaredEffects,
          exactEffects = meta.exactEffects
        )
    )

  private def builtin[$: P]: P[BuiltinDef] =
    P(
      for
        header <- builtinHeading
        meta <- callableMetadata
        desc <- descriptionParagraph
        _ <- examples
      yield
        val (name, inputs, output) = header
        val provider = meta.provider.getOrElse(sys.error(s"Builtin '$name' must declare @provider"))
        val effects = meta.declaredEffects.getOrElse(sys.error(s"Builtin '$name' must declare @effects"))
        BuiltinDef(name, inputs, output, desc, provider, effects, exactEffects = meta.exactEffects)
    )

  /** Parses `### Flow: Name(params) -> [name:]type`. */
  private def flowHeading[$: P]: P[(String, List[Port], Port)] =
    P(
      "###" ~ ws.rep(1) ~ "Flow:" ~ ws.rep(1) ~ ident ~ ws.rep ~
        portList ~ ws.rep ~ "->" ~ ws.rep ~ outputSpec ~
        CharsWhile(_ != '\n', 0) ~ nl
    ).map { case (name, inputs, (optOutName, tpe)) => (name, inputs, Port(optOutName.getOrElse(name), tpe)) }

  private def flowBodyText[$: P]: P[String] =
    P((!("###") ~ (CharsWhile(_ != '\n', 0) ~ nl).!).rep.map(_.mkString))

  private def parseInlineFlowExpr(text: String): RawFlowExpr =
    parse(text, inlineFlowExpr(using _)) match
      case Parsed.Success(value, _) => value
      case failure: Parsed.Failure  => sys.error(failure.trace().longAggregateMsg)

  private def parseLoopBindings(text: String): List[(String, RawFlowExpr)] =
    parse(text, loopHeaderExpr(using _)) match
      case Parsed.Success(value, _) => value
      case failure: Parsed.Failure  => sys.error(failure.trace().longAggregateMsg)

  private final case class FlowLine(number: Int, text: String):
    val indent: Int = text.takeWhile(c => c == ' ' || c == '\t').foldLeft(0) {
      case (acc, ' ') => acc + 1
      case (acc, '\t') => acc + 2
      case (acc, _) => acc
    }
    val stripped: String = text.dropWhile(c => c == ' ' || c == '\t')
    val content: String =
      val withoutBullet =
        if stripped.startsWith("- ") then stripped.drop(2)
        else if stripped == "-" then ""
        else stripped
      withoutBullet.trim

  private def parseFlowBody(
      name: String,
      inputs: List[Port],
      output: Port,
      bodyText: String,
      declaredEffects: Option[EffectSet]
  ): RawFlow =
    val lines = bodyText.linesIterator.zipWithIndex.map { case (line, idx) => FlowLine(idx + 1, line) }.toVector

    def syntaxError(line: FlowLine, message: String): Nothing =
      sys.error(s"Flow '$name' line ${line.number}: $message")

    def statementStart(line: FlowLine): Boolean =
      line.content.nonEmpty && (line.content.startsWith("yield") || line.content.contains("="))

    def nextNonBlank(start: Int, stopIndentExclusive: Int): Option[Int] =
      var idx = start
      while idx < lines.length do
        val line = lines(idx)
        if line.content.isEmpty then idx += 1
        else if line.indent <= stopIndentExclusive then return None
        else return Some(idx)
      None

    def parseBlockExpr(currentIndent: Int, nextIdx: Int): (RawFlowExpr, Int) =
      nextNonBlank(nextIdx, currentIndent) match
        case Some(idx) =>
          val line = lines(idx)
          if line.content == "do:" then
            val (region, afterRegion) = parseDoRegion(idx + 1, line.indent)
            (RawFlowExpr.Do(region), afterRegion)
          else if line.content.startsWith("loop ") then
            parseLoopExpr(line.content, line.indent, idx + 1)
          else if line.content.startsWith("if ") then
            parseIfExpr(line.content, line.indent, idx + 1)
          else if line.content.startsWith("yield") || line.content.startsWith("recur") then
            (parseInlineFlowExpr(line.content), idx + 1)
          else syntaxError(line, s"Expected an indented block expression after '=', found '${line.content}'")
        case None =>
          sys.error(s"Flow '$name' has an incomplete multiline expression")

    def parseExprFromRhs(rhs: String, currentIndent: Int, nextIdx: Int): (RawFlowExpr, Int) =
      val trimmed = rhs.trim
      if trimmed.isEmpty then parseBlockExpr(currentIndent, nextIdx)
      else if trimmed == "do:" then
        val (region, afterRegion) = parseDoRegion(nextIdx, currentIndent)
        (RawFlowExpr.Do(region), afterRegion)
      else if trimmed.startsWith("loop ") then
        parseLoopExpr(trimmed, currentIndent, nextIdx)
      else if trimmed.startsWith("if ") && !trimmed.contains(" else ") then
        parseIfExpr(trimmed, currentIndent, nextIdx)
      else (parseInlineFlowExpr(trimmed), nextIdx)

    def parseStandaloneExpr(line: FlowLine, nextIdx: Int): (RawFlowExpr, Int) =
      val content = line.content
      if content.startsWith("if ") && !content.contains(" else ") then parseIfExpr(content, line.indent, nextIdx)
      else if content.startsWith("loop ") then parseLoopExpr(content, line.indent, nextIdx)
      else if content == "do:" then
        val (region, afterRegion) = parseDoRegion(nextIdx, line.indent)
        (RawFlowExpr.Do(region), afterRegion)
      else (parseInlineFlowExpr(content), nextIdx)

    def parseIfBranch(header: String, currentIndent: Int, nextIdx: Int): (RawFlowExpr, Int) =
      val trimmed = header.trim
      if trimmed.isEmpty then parseBlockExpr(currentIndent, nextIdx)
      else if trimmed == "do:" then
        val (region, afterRegion) = parseDoRegion(nextIdx, currentIndent)
        (RawFlowExpr.Do(region), afterRegion)
      else if trimmed.startsWith("if ") && !trimmed.contains(" else ") then
        parseIfExpr(trimmed, currentIndent, nextIdx)
      else
        (parseInlineFlowExpr(trimmed), nextIdx)

    def parseIfExpr(header: String, currentIndent: Int, nextIdx: Int): (RawFlowExpr, Int) =
      val thenMarker = " then"
      val thenIdx = header.indexOf(thenMarker)
      if thenIdx < 0 then sys.error(s"Flow '$name' has malformed if expression: '$header'")
      val condText = header.substring(2, thenIdx).trim
      if condText.isEmpty then sys.error(s"Flow '$name' has empty if condition")
      val condExpr = parseInlineFlowExpr(condText)
      val thenHeader = header.substring(thenIdx + thenMarker.length)
      val (thenExpr, afterThen) = parseIfBranch(thenHeader, currentIndent, nextIdx)
      val elseLineIdx = nextNonBlank(afterThen, currentIndent - 1).getOrElse {
        sys.error(s"Flow '$name' if expression is missing else branch")
      }
      val elseLine = lines(elseLineIdx)
      if elseLine.indent != currentIndent || !elseLine.content.startsWith("else") then
        syntaxError(elseLine, "Expected else branch aligned with if")
      val elseHeader = elseLine.content.stripPrefix("else")
      val (elseExpr, afterElse) = parseIfBranch(elseHeader, currentIndent, elseLineIdx + 1)
      (RawFlowExpr.IfThenElse(condExpr, thenExpr, elseExpr), afterElse)

    def parseAssignment(line: FlowLine, nextIdx: Int): (RawFlowSurfaceStmt.Bind, Int) =
      val eq = line.content.indexOf('=')
      if eq < 0 then syntaxError(line, s"Expected assignment, found '${line.content}'")
      val target = line.content.substring(0, eq).trim
      val rhs = line.content.substring(eq + 1)
      if target.isEmpty then syntaxError(line, "Assignment target is empty")
      val (expr, afterExpr) = parseExprFromRhs(rhs, line.indent, nextIdx)
      (RawFlowSurfaceStmt.Bind(target, expr), afterExpr)

    def parseMutableDecl(line: FlowLine, nextIdx: Int): (RawFlowSurfaceStmt.Bind, Int) =
      val prefix = "var "
      val rest = line.content.stripPrefix(prefix)
      val eq = rest.indexOf('=')
      if eq < 0 then syntaxError(line, s"Expected mutable declaration, found '${line.content}'")
      val target = rest.substring(0, eq).trim
      val rhs = rest.substring(eq + 1)
      if target.isEmpty then syntaxError(line, "Mutable declaration target is empty")
      val (expr, afterExpr) = parseExprFromRhs(rhs, line.indent, nextIdx)
      (RawFlowSurfaceStmt.Bind(target, expr, isMutableDecl = true), afterExpr)

    def parseReassignment(line: FlowLine, nextIdx: Int): (RawFlowSurfaceStmt.Bind, Int) =
      val idx = line.content.indexOf(":=")
      if idx < 0 then syntaxError(line, s"Expected reassignment, found '${line.content}'")
      val target = line.content.substring(0, idx).trim
      val rhs = line.content.substring(idx + 2)
      if target.isEmpty then syntaxError(line, "Reassignment target is empty")
      val (expr, afterExpr) = parseExprFromRhs(rhs, line.indent, nextIdx)
      (RawFlowSurfaceStmt.Bind(target, expr, isReassign = true), afterExpr)

    def parseRegionStmt(line: FlowLine, nextIdx: Int): (RawFlowStmt, Int) =
      val eq = line.content.indexOf('=')
      if eq < 0 then syntaxError(line, s"Expected assignment or yield, found '${line.content}'")
      val target = line.content.substring(0, eq).trim
      val rhs = line.content.substring(eq + 1)
      val (expr, afterExpr) = parseExprFromRhs(rhs, line.indent, nextIdx)
      if target == "_" then (RawFlowStmt.Discard(expr), afterExpr)
      else if target.isEmpty then syntaxError(line, "Assignment target is empty")
      else (RawFlowStmt.Let(target, expr), afterExpr)

    def parseYield(line: FlowLine, nextIdx: Int): (RawFlowExpr, Int) =
      val rhs = line.content.stripPrefix("yield")
      parseExprFromRhs(rhs, line.indent, nextIdx)

    def parseDoRegion(startIdx: Int, doIndent: Int): (RawFlowRegion, Int) =
      val bodyStart = nextNonBlank(startIdx, doIndent).getOrElse {
        sys.error(s"Flow '$name' has an empty do: region")
      }
      val bodyIndent = lines(bodyStart).indent
      var idx = bodyStart
      var statements = List.empty[RawFlowStmt]
      var resultExpr: Option[RawFlowExpr] = None
      while idx < lines.length && resultExpr.isEmpty do
        val line = lines(idx)
        if line.content.isEmpty then idx += 1
        else if line.indent < bodyIndent then
          syntaxError(line, "Expected yield before leaving do: region")
        else if line.indent != bodyIndent then
          syntaxError(line, s"Unexpected indentation in do: region: '${line.text}'")
        else if line.content.startsWith("yield") then
          val (expr, afterYield) = parseYield(line, idx + 1)
          resultExpr = Some(expr)
          idx = afterYield
        else if line.content.contains("=") && !line.content.startsWith("if ") && !line.content.startsWith("loop ") then
          val (stmt, afterStmt) = parseRegionStmt(line, idx + 1)
          statements = statements :+ stmt
          idx = afterStmt
        else
          val (expr, afterExpr) = parseStandaloneExpr(line, idx + 1)
          resultExpr = Some(expr)
          idx = afterExpr

      val result = resultExpr.getOrElse(sys.error(s"Flow '$name' do: region is missing a final expression"))
      while idx < lines.length && lines(idx).content.isEmpty do idx += 1
      (RawFlowRegion(statements, result), idx)

    def parseLoopExpr(header: String, loopIndent: Int, nextIdx: Int): (RawFlowExpr, Int) =
      val bindings = parseLoopBindings(header)
      val bodyStart = nextNonBlank(nextIdx, loopIndent).getOrElse {
        sys.error(s"Flow '$name' has an empty loop body")
      }
      val bodyIndent = lines(bodyStart).indent
      var idx = bodyStart
      var statements = List.empty[RawFlowStmt]
      var resultExpr: Option[RawFlowExpr] = None
      while idx < lines.length && resultExpr.isEmpty do
        val line = lines(idx)
        if line.content.isEmpty then idx += 1
        else if line.indent < bodyIndent then
          syntaxError(line, "Loop body is missing a final expression")
        else if line.indent != bodyIndent then
          syntaxError(line, s"Unexpected indentation in loop body: '${line.text}'")
        else if line.content.contains("=") && !line.content.startsWith("if ") && !line.content.startsWith("loop ") then
          val (stmt, afterStmt) = parseRegionStmt(line, idx + 1)
          statements = statements :+ stmt
          idx = afterStmt
        else
          val (expr, afterExpr) = parseStandaloneExpr(line, idx + 1)
          resultExpr = Some(expr)
          idx = afterExpr

      val result = resultExpr.getOrElse(sys.error(s"Flow '$name' loop body is missing a final expression"))
      while idx < lines.length && lines(idx).content.isEmpty do idx += 1
      (RawFlowExpr.Loop(bindings, RawFlowRegion(statements, result)), idx)

    def parseWhile(line: FlowLine, nextIdx: Int): (RawFlowSurfaceStmt.While, Int) =
      val suffix = line.content.stripPrefix("while").trim
      if !suffix.endsWith(":") then syntaxError(line, s"Malformed while statement: '${line.content}'")
      val condText = suffix.dropRight(1).trim
      if condText.isEmpty then syntaxError(line, "While condition is empty")
      val condExpr = parseInlineFlowExpr(condText)
      val bodyStart = nextNonBlank(nextIdx, line.indent).getOrElse {
        sys.error(s"Flow '$name' has an empty while body")
      }
      val bodyIndent = lines(bodyStart).indent
      val (body, afterBody) = parseSurfaceStatements(bodyStart, bodyIndent)
      (RawFlowSurfaceStmt.While(condExpr, body), afterBody)

    def parseSurfaceStatements(startIdx: Int, indent: Int): (List[RawFlowSurfaceStmt], Int) =
      var idx = startIdx
      var statements = List.empty[RawFlowSurfaceStmt]
      while idx < lines.length do
        val line = lines(idx)
        if line.content.isEmpty then idx += 1
        else if line.indent < indent then return (statements, idx)
        else if line.indent != indent then
          syntaxError(line, s"Unexpected indentation: '${line.text}'")
        else if line.content.startsWith("yield") then
          if indent == 0 then syntaxError(line, "Top-level flow bodies cannot use yield")
          else return (statements, idx)
        else if line.content.startsWith("while ") then
          val (stmt, afterStmt) = parseWhile(line, idx + 1)
          statements = statements :+ stmt
          idx = afterStmt
        else if line.content.startsWith("var ") then
          val (stmt, afterStmt) = parseMutableDecl(line, idx + 1)
          statements = statements :+ stmt
          idx = afterStmt
        else if line.content.contains(":=") then
          val (stmt, afterStmt) = parseReassignment(line, idx + 1)
          statements = statements :+ stmt
          idx = afterStmt
        else if statementStart(line) then
          val (stmt, afterStmt) = parseAssignment(line, idx + 1)
          statements = statements :+ stmt
          idx = afterStmt
        else if indent == 0 then
          if statements.nonEmpty then syntaxError(line, s"Unexpected content after flow statements started: '${line.content}'")
          else idx += 1
        else return (statements, idx)
      (statements, idx)

    val (surfaceStatements, _) = parseSurfaceStatements(0, 0)
    RawFlow(name, inputs, output, surfaceStatements, declaredEffects, exactEffects = false)

  private def flow[$: P]: P[RawFlow] =
    P(
      for
        header <- flowHeading
        meta <- callableMetadata
        body <- flowBodyText
      yield
        val (name, ins, out) = header
        parseFlowBody(name, ins, out, body, meta.declaredEffects).copy(exactEffects = meta.exactEffects)
    )

  /** Tolerant skip: consumes one item that is not a block or flow heading. Handles HR separators (`---`), blank lines,
    * and any other content line.
    */
  private def skipItem[$: P]: P[Unit] =
    P("---" ~ CharsWhile(_ != '\n', 0) ~ nl | nl | anyLine)

  private def topLevel[$: P]: P[Option[Product]] =
    P((structDecl | builtin | effect | block | flow).map(Some(_)) | skipItem.map(_ => None))

  private def parser[$: P]: P[Seq[Product]] =
    P(topLevel.rep.map(_.flatten))

  /** Converts the currently supported flow syntax into the structured source-flow AST.
    *
    * Call-site identity is assigned in source order, including nested calls.
    */
  private def toFlowSource(raw: RawFlow): Flow =
    var nextCallIdx = 0

    def lowerRegion(region: RawFlowRegion): FlowRegion =
      val statements = region.statements.map {
        case RawFlowStmt.Let(name, expr) => FlowStmt.Let(FlowBinding(name, lowerExpr(expr)))
        case RawFlowStmt.Discard(expr)   => FlowStmt.Discard(lowerExpr(expr))
      }
      FlowRegion(statements, lowerExpr(region.result))

    def lowerExpr(expr: RawFlowExpr): FlowExpr = expr match
      case RawFlowExpr.Var(name) => FlowExpr.Var(name)
      case RawFlowExpr.Literal(value) => FlowExpr.Literal(value)
      case RawFlowExpr.Do(region) => FlowExpr.Do(lowerRegion(region))
      case RawFlowExpr.Yield(expr) => FlowExpr.Yield(lowerExpr(expr))
      case RawFlowExpr.Recur(args) => FlowExpr.Recur(args.map(lowerExpr))
      case RawFlowExpr.Loop(bindings, body) =>
        val loweredBody = lowerRegion(body)
        FlowExpr.Loop(
          bindings.map { case (name, value) => LoopBinding(name, lowerExpr(value)) },
          LoopBody(loweredBody.statements, loweredBody.result)
        )
      case RawFlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
        FlowExpr.IfThenElse(lowerExpr(cond), lowerExpr(thenBranch), lowerExpr(elseBranch))
      case RawFlowExpr.StructLiteral(fields) =>
        FlowExpr.StructLiteral(fields.map { case (name, value) => name -> lowerExpr(value) })
      case RawFlowExpr.ArrayLiteral(items) =>
        FlowExpr.ArrayLiteral(items.map(lowerExpr))
      case RawFlowExpr.Field(target, name) => FlowExpr.Field(lowerExpr(target), name)
      case RawFlowExpr.Index(target, index) => FlowExpr.Index(lowerExpr(target), lowerExpr(index))
      case RawFlowExpr.Call(calleeName, args) =>
        nextCallIdx += 1
        val callId = callIdFor(raw.name, nextCallIdx - 1, calleeName)
        FlowExpr.Call(callId, calleeName, args.map(lowerExpr))

    def isSugared(stmt: RawFlowSurfaceStmt): Boolean = stmt match
      case RawFlowSurfaceStmt.Bind(_, _, isMutableDecl, isReassign) => isMutableDecl || isReassign
      case RawFlowSurfaceStmt.While(_, _)                           => true

    def lowerCoreBind(stmt: RawFlowSurfaceStmt.Bind): FlowStmt =
      val lowered = lowerExpr(stmt.expr)
      if stmt.result == "_" then FlowStmt.Discard(lowered)
      else FlowStmt.Let(FlowBinding(stmt.result, lowered))

    def lowerSurfaceBlock(
        statements: List[RawFlowSurfaceStmt],
        mutableVars: List[String],
        exitExpr: => FlowExpr
    ): FlowRegion =
      statements match
        case Nil => FlowRegion(Nil, exitExpr)
        case RawFlowSurfaceStmt.Bind(result, expr, isMutableDecl, isReassign) :: tail =>
          if isMutableDecl && mutableVars.contains(result) then
            sys.error(s"Flow '${raw.name}' redeclares mutable variable '$result'")
          if isReassign && !mutableVars.contains(result) then
            sys.error(s"Flow '${raw.name}' reassigns '$result' without a preceding 'var' declaration")
          if !isReassign && !isMutableDecl && mutableVars.contains(result) then
            sys.error(s"Flow '${raw.name}' must use ':=' to update mutable variable '$result'")
          val nextMutableVars = if isMutableDecl then mutableVars :+ result else mutableVars
          val tailRegion = lowerSurfaceBlock(tail, nextMutableVars, exitExpr)
          (if result == "_" then FlowStmt.Discard(lowerExpr(expr)) else FlowStmt.Let(FlowBinding(result, lowerExpr(expr)))) match
            case stmt => tailRegion.copy(statements = stmt :: tailRegion.statements)
        case RawFlowSurfaceStmt.While(cond, body) :: tail =>
          val carried = mutableVars.distinct
          val bodyRegion = lowerSurfaceBlock(body, carried, FlowExpr.Recur(carried.map(FlowExpr.Var.apply)))
          val exitRegion = lowerSurfaceBlock(tail, carried, exitExpr)
          val loopExpr = FlowExpr.Loop(
            carried.map(name => LoopBinding(name, FlowExpr.Var(name))),
            LoopBody(
              Nil,
              FlowExpr.IfThenElse(
                lowerExpr(cond),
                FlowExpr.Do(bodyRegion),
                FlowExpr.Do(exitRegion.copy(result = FlowExpr.Yield(exitRegion.result)))
              )
            )
          )
          FlowRegion(Nil, loopExpr)

    val statements =
      if raw.surfaceStatements.exists(isSugared) then
        val region =
          lowerSurfaceBlock(
            raw.surfaceStatements,
            Nil,
            if raw.output.tpe == FormosaType.Unit then FlowExpr.Literal(FlowLiteral.Unit) else FlowExpr.Var(raw.output.name)
          )
        if raw.output.tpe == FormosaType.Unit then List(FlowStmt.Discard(FlowExpr.Do(region)))
        else List(FlowStmt.Let(FlowBinding(raw.output.name, FlowExpr.Do(region))))
      else
        raw.surfaceStatements.collect { case bind: RawFlowSurfaceStmt.Bind => lowerCoreBind(bind) }

    Flow(raw.name, raw.inputs, raw.output, statements.toList, raw.declaredEffects, raw.exactEffects)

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
        val builtins = value.collect { case b: BuiltinDef => b }.toList
        val rawFlows = value.collect { case rf: RawFlow  => rf }.toList
        (extractImportPaths(src), RawProgramDef(structs, blocks, builtins, rawFlows))
      case failure: Parsed.Failure =>
        sys.error(failure.trace().longAggregateMsg)

  /** Validates and desugars a [[RawProgramDef]] into a [[ProgramDef]].
    *
    * Called once on the fully-merged raw data so that cross-file references (blocks and flows
    * from imported files) are in scope during flow desugaring.
    */
  private[lang] def buildProgramDef(raw: RawProgramDef): ProgramDef =
    val RawProgramDef(structs, blocks, builtins, rawFlows) = raw

    // Validate struct field types in declaration order (no forward refs inside structs).
    structs.foldLeft(Set.empty[String]) { (knownSoFar, s) =>
      s.fields.foreach { f =>
        if !FormosaType.isKnownType(f.tpe, knownSoFar) then
          sys.error(s"Unknown type '${f.tpe}' in struct '${s.name}.${f.name}'")
      }
      knownSoFar + s.name
    }

    val structNames = structs.map(_.name).toSet

    // Validate block port types.
    blocks.foreach { b =>
      b.inputs.foreach { p =>
        if p.tpe == FormosaType.Unit then
          sys.error(s"'unit' is not a valid input type in block '${b.name}.${p.name}'")
        if !FormosaType.isKnownType(p.tpe, structNames) then
          sys.error(s"Unknown type '${p.tpe}' in block '${b.name}'")
      }
      if !FormosaType.isKnownType(b.output.tpe, structNames) then
        sys.error(s"Unknown type '${b.output.tpe}' in block '${b.name}'")
    }

    builtins.foreach { builtin =>
      builtin.inputs.foreach { p =>
        if p.tpe == FormosaType.Unit then
          sys.error(s"'unit' is not a valid input type in builtin '${builtin.name}.${p.name}'")
        if !FormosaType.isKnownType(p.tpe, structNames) then
          sys.error(s"Unknown type '${p.tpe}' in builtin '${builtin.name}'")
      }
      if !FormosaType.isKnownType(builtin.output.tpe, structNames) then
        sys.error(s"Unknown type '${builtin.output.tpe}' in builtin '${builtin.name}'")
      if builtin.provider.isBlank then
        sys.error(s"Builtin '${builtin.name}' must declare a non-empty @provider")
      if builtin.declaredEffects.isEmpty then
        sys.error(s"Builtin '${builtin.name}' must declare non-empty @effects")
    }

    val blocksWithEffects = blocks.map { block =>
      if block.isEffect && block.declaredEffects.forall(_.isEmpty) then
        sys.error(s"Effect block '${block.name}' must declare @effects")
      if !block.isEffect && block.declaredEffects.exists(_.nonEmpty) then
        sys.error(s"Pure block '${block.name}' cannot declare @effects; use '### Effect:' or a future builtin instead")
      val inferredEffects =
        if block.isEffect then block.declaredEffects.getOrElse(EffectSet.empty)
        else EffectSet.empty
      if block.exactEffects && block.declaredEffects.exists(_ != inferredEffects) then
        sys.error(
          s"Block '${block.name}' exact @effects {${block.declaredEffects.map(EffectSet.render).getOrElse("")}} do not match inferred effects {${EffectSet.render(inferredEffects)}}"
        )
      block.copy(inferredEffects = inferredEffects)
    }

    val blockMap = blocksWithEffects.map(b => b.name -> b).toMap
    val builtinMap = builtins.map(b => b.name -> b).toMap
    val flows = rawFlows.map(toFlowSource)

    def validateExpr(expr: FlowExpr, flowName: String, visibleFlows: Set[String], insideLoop: Boolean = false): Unit = expr match
      case FlowExpr.Var(_) | FlowExpr.Literal(_) => ()
      case FlowExpr.StructLiteral(fields) =>
        fields.foreach { case (_, value) => validateExpr(value, flowName, visibleFlows, insideLoop) }
      case FlowExpr.ArrayLiteral(items) =>
        items.foreach(validateExpr(_, flowName, visibleFlows, insideLoop))
      case FlowExpr.Field(target, _) =>
        validateExpr(target, flowName, visibleFlows, insideLoop)
      case FlowExpr.Index(target, index) =>
        validateExpr(target, flowName, visibleFlows, insideLoop)
        validateExpr(index, flowName, visibleFlows, insideLoop)
      case FlowExpr.Call(_, calleeName, args) =>
        if calleeName.equalsIgnoreCase("Main") then
          sys.error(s"Flow 'Main' cannot be called from flow '$flowName'")
        if !blockMap.contains(calleeName) && !builtinMap.contains(calleeName) && !visibleFlows.contains(calleeName) then
          sys.error(s"Unknown block, builtin, or flow '$calleeName' referenced in flow '$flowName'")
        args.foreach(validateExpr(_, flowName, visibleFlows, insideLoop))
      case FlowExpr.Do(region) =>
        region.statements.foreach {
          case FlowStmt.Let(FlowBinding(_, value)) => validateExpr(value, flowName, visibleFlows, insideLoop)
          case FlowStmt.Discard(value)             => validateExpr(value, flowName, visibleFlows, insideLoop)
        }
        validateExpr(region.result, flowName, visibleFlows, insideLoop)
      case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
        validateExpr(cond, flowName, visibleFlows, insideLoop)
        validateExpr(thenBranch, flowName, visibleFlows, insideLoop)
        validateExpr(elseBranch, flowName, visibleFlows, insideLoop)
      case FlowExpr.Yield(value) =>
        if !insideLoop then sys.error(s"'yield' may only appear inside loop bodies in flow '$flowName'")
        validateExpr(value, flowName, visibleFlows, insideLoop = true)
      case FlowExpr.Recur(args) =>
        if !insideLoop then sys.error(s"'recur' may only appear inside loop bodies in flow '$flowName'")
        args.foreach(validateExpr(_, flowName, visibleFlows, insideLoop = true))
      case FlowExpr.Loop(bindings, body) =>
        def validateLoopControl(expr: FlowExpr): Unit = expr match
          case FlowExpr.Yield(value) =>
            validateExpr(value, flowName, visibleFlows, insideLoop = true)
          case FlowExpr.Recur(args) =>
            if args.length != bindings.length then
              sys.error(
                s"'recur' in flow '$flowName' expects ${bindings.length} argument(s) to match loop-carried bindings, got ${args.length}"
              )
            args.foreach(validateExpr(_, flowName, visibleFlows, insideLoop = true))
          case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
            validateExpr(cond, flowName, visibleFlows, insideLoop = true)
            validateLoopControl(thenBranch)
            validateLoopControl(elseBranch)
          case FlowExpr.Do(region) =>
            region.statements.foreach {
              case FlowStmt.Let(FlowBinding(_, value)) => validateExpr(value, flowName, visibleFlows, insideLoop = true)
              case FlowStmt.Discard(value)             => validateExpr(value, flowName, visibleFlows, insideLoop = true)
            }
            validateLoopControl(region.result)
          case other =>
            sys.error(
              s"Loop body in flow '$flowName' must terminate with yield/recur (optionally through if/do), found '${other}'"
            )

        bindings.foreach(binding => validateExpr(binding.initialValue, flowName, visibleFlows, insideLoop = false))
        body.statements.foreach {
          case FlowStmt.Let(FlowBinding(_, value)) => validateExpr(value, flowName, visibleFlows, insideLoop = true)
          case FlowStmt.Discard(value)             => validateExpr(value, flowName, visibleFlows, insideLoop = true)
        }
        validateLoopControl(body.result)

    flows.foldLeft(Set.empty[String]) { (visible, flow) =>
      flow.statements.foreach {
        case FlowStmt.Let(FlowBinding(_, expr)) => validateExpr(expr, flow.name, visible)
        case FlowStmt.Discard(expr)             => validateExpr(expr, flow.name, visible)
      }
      visible + flow.name
    }

    def inferExprEffects(expr: FlowExpr, visibleFlowEffects: Map[String, EffectSet]): EffectSet = expr match
      case FlowExpr.Var(_) | FlowExpr.Literal(_) => EffectSet.empty
      case FlowExpr.StructLiteral(fields) =>
        fields.foldLeft(EffectSet.empty) { case (acc, (_, value)) => acc ++ inferExprEffects(value, visibleFlowEffects) }
      case FlowExpr.ArrayLiteral(items) =>
        items.foldLeft(EffectSet.empty)((acc, item) => acc ++ inferExprEffects(item, visibleFlowEffects))
      case FlowExpr.Field(target, _) =>
        inferExprEffects(target, visibleFlowEffects)
      case FlowExpr.Index(target, index) =>
        inferExprEffects(target, visibleFlowEffects) ++ inferExprEffects(index, visibleFlowEffects)
      case FlowExpr.Call(_, calleeName, args) =>
        val calleeEffects =
          blockMap.get(calleeName).map(_.effectiveEffects)
            .orElse(builtinMap.get(calleeName).map(_.effectiveEffects))
            .orElse(visibleFlowEffects.get(calleeName))
            .getOrElse(EffectSet.empty)
        args.foldLeft(calleeEffects)((acc, arg) => acc ++ inferExprEffects(arg, visibleFlowEffects))
      case FlowExpr.Do(region) =>
        inferRegionEffects(region, visibleFlowEffects)
      case FlowExpr.IfThenElse(cond, thenBranch, elseBranch) =>
        inferExprEffects(cond, visibleFlowEffects) ++
          inferExprEffects(thenBranch, visibleFlowEffects) ++
          inferExprEffects(elseBranch, visibleFlowEffects)
      case FlowExpr.Yield(value) =>
        inferExprEffects(value, visibleFlowEffects)
      case FlowExpr.Recur(args) =>
        args.foldLeft(EffectSet.empty)((acc, arg) => acc ++ inferExprEffects(arg, visibleFlowEffects))
      case FlowExpr.Loop(bindings, body) =>
        bindings.foldLeft(inferLoopBodyEffects(body, visibleFlowEffects)) { (acc, binding) =>
          acc ++ inferExprEffects(binding.initialValue, visibleFlowEffects)
        }

    def inferStmtEffects(stmt: FlowStmt, visibleFlowEffects: Map[String, EffectSet]): EffectSet = stmt match
      case FlowStmt.Let(FlowBinding(_, expr)) => inferExprEffects(expr, visibleFlowEffects)
      case FlowStmt.Discard(expr)             => inferExprEffects(expr, visibleFlowEffects)

    def inferRegionEffects(region: FlowRegion, visibleFlowEffects: Map[String, EffectSet]): EffectSet =
      region.statements.foldLeft(inferExprEffects(region.result, visibleFlowEffects)) { (acc, stmt) =>
        acc ++ inferStmtEffects(stmt, visibleFlowEffects)
      }

    def inferLoopBodyEffects(body: LoopBody, visibleFlowEffects: Map[String, EffectSet]): EffectSet =
      body.statements.foldLeft(inferExprEffects(body.result, visibleFlowEffects)) { (acc, stmt) =>
        acc ++ inferStmtEffects(stmt, visibleFlowEffects)
      }

    val flowsWithEffects = flows.foldLeft((List.empty[Flow], Map.empty[String, EffectSet])) {
      case ((acc, visible), flow) =>
        val inferredEffects = flow.statements.foldLeft(EffectSet.empty) { (effects, stmt) =>
          effects ++ inferStmtEffects(stmt, visible)
        }
        flow.declaredEffects.foreach { declared =>
          if flow.exactEffects && inferredEffects != declared then
            sys.error(
              s"Flow '${flow.name}' exact @effects {${EffectSet.render(declared)}} do not match inferred effects {${EffectSet.render(inferredEffects)}}"
            )
          else if !flow.exactEffects && !inferredEffects.subsetOf(declared) then
            sys.error(
              s"Flow '${flow.name}' inferred effects {${EffectSet.render(inferredEffects)}} exceed declared @effects {${EffectSet.render(declared)}}"
            )
        }
        val enrichedFlow = flow.copy(inferredEffects = inferredEffects)
        (acc :+ enrichedFlow, visible + (flow.name -> enrichedFlow.effectiveEffects))
    }._1

    val orderedFlows = flowsWithEffects.map(FlowNormalizer.normalize)

    // Build flowDefs incrementally so each flow can only reference previously defined flows.
    val normalizedFlows = orderedFlows.foldLeft((List.empty[NormalizedFlow], Map.empty[String, OrderedFlow])) {
      case ((acc, seen), orderedFlow) =>
        val lowered = scala.util.Try(FlowNormalizer.lower(orderedFlow, blockMap, seen)).toOption
        val nextSeen = lowered.fold(seen)(_ => seen + (orderedFlow.name -> orderedFlow))
        (lowered.fold(acc)(acc :+ _), nextSeen)
    }._1

    // Validate flow port types.
    flowsWithEffects.foreach { f =>
      f.inputs.foreach { p =>
        if p.tpe == FormosaType.Unit then
          sys.error(s"'unit' is not a valid input type in flow '${f.name}.${p.name}'")
        if !FormosaType.isKnownType(p.tpe, structNames) then
          sys.error(s"Unknown type '${p.tpe}' in flow '${f.name}'")
      }
      List(f.output).foreach { p =>
        if !FormosaType.isKnownType(p.tpe, structNames) then
          sys.error(s"Unknown type '${p.tpe}' in flow '${f.name}'")
      }
    }

    ProgramDef(structs, blocksWithEffects, builtins, flowsWithEffects, orderedFlows, normalizedFlows)

  /** Parses a Formosa markdown source file into a [[ProgramDef]]. */
  def parseProgramDef(src: String): ProgramDef =
    val (_, raw) = parseRaw(src)
    buildProgramDef(raw)
