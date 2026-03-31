package lang.ast

import ujson.Value

object ASTToolkit:

  private val ind = "  "
  private def pad(level: Int): String = ind * level

  def astToWat(ast: ujson.Value): String =
    val _ = ast("name").str

    val params = ast("params").arr.map(p => s"(param ${p.str})")
    val results = ast("results").arr.headOption.map(r => s"(result ${r.str})").toList
    val locals = ast("locals").arr.map(l => s"(local ${l.str})")

    val funcSig = (List("(export \"run\")") ++ params ++ results).mkString(" ")
    val localsLine = locals.mkString(" ")
    val opsBody = ast("ops").arr.value.map(op => formatOp(op, 2)).mkString("\n" + pad(2))
    val bodyLines = Seq(localsLine, opsBody).filter(_.nonEmpty).map(pad(2) + _).mkString("\n")

    s"""(module
       |  (func $funcSig
       |${if bodyLines.nonEmpty then bodyLines + "\n" else ""}  )
       |)""".stripMargin

  /** Formats a list of ops, each prefixed with the given indent level. */
  private def formatOpList(ops: ujson.Arr, level: Int): String =
    ops.value.map(op => pad(level) + formatOp(op, level)).mkString("\n")

  /** Formats a single op into its WAT S-expression. The returned string has no leading whitespace; the caller prefixes
    * with [[pad]](level). For compound ops (if, block, loop) the closing `)` is indented at `level`, keeping the
    * nesting visually balanced.
    */
  private def formatOp(op: ujson.Value, level: Int): String =
    op("op").str match
      case "local.get" => s"(local.get ${op("idx").num.toInt})"
      case "local.set" => s"(local.set ${op("idx").num.toInt})"
      case "local.tee" => s"(local.tee ${op("idx").num.toInt})"
      case "const"     => s"(${op("type").str}.const ${formatNum(op)})"

      case name @ ("add" | "sub" | "mul" | "div_s" | "div_u" | "rem_s" | "rem_u") =>
        s"(${op("type").str}.$name)"

      case name @ ("eq" | "ne" | "lt_s" | "lt_u" | "gt_s" | "gt_u" | "le_s" | "le_u" | "ge_s" | "ge_u" | "lt" | "gt" |
          "le" | "ge") =>
        s"(${op("type").str}.$name)"

      case "eqz" =>
        s"(${op("type").str}.eqz)"

      case "if" =>
        val result = formatResult(op)
        val thenBody = formatOpList(op("then").arr, level + 2)
        val elseClause = op.obj
          .get("else")
          .filter(_.arr.value.nonEmpty)
          .map { els => s"\n${pad(level + 1)}(else\n${formatOpList(els.arr, level + 2)}\n${pad(level + 1)})" }
          .getOrElse("")

        s"(if$result\n${pad(level + 1)}(then\n$thenBody\n${pad(level + 1)})$elseClause\n${pad(level)})"

      case "block" =>
        val result = formatResult(op)
        s"(block$result\n${formatOpList(op("body").arr, level + 1)}\n${pad(level)})"

      case "loop" =>
        val result = formatResult(op)
        s"(loop$result\n${formatOpList(op("body").arr, level + 1)}\n${pad(level)})"

      case "br"     => s"(br ${op("depth").num.toInt})"
      case "br_if"  => s"(br_if ${op("depth").num.toInt})"
      case "return" => "(return)"
      case "select" => "(select)"
      case "drop"   => "(drop)"

      case other => throw new IllegalArgumentException(s"Unsupported op '$other'")

  private def formatResult(op: Value) =
    op.obj.get("result").map(r => s" (result ${r.str})").getOrElse("")

  private def formatNum(op: ujson.Value): String =
    if op("type").str.startsWith("i")
    then op("value").num.toLong.toString
    else op("value").num.toString
