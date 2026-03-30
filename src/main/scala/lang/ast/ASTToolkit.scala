package lang.ast

object ASTToolkit:
  def astToWat(ast: ujson.Value): String =
    // Trigger schema-required read; otherwise unused
    val _ = ast("name").str

    val params = ast("params").arr.map(parameter => s"(param ${parameter.str})")
    val results = ast("results").arr.headOption.map(result => s"(result ${result.str})").toList
    val locals = ast("locals").arr.map(local => s"(local ${local.str})")
    val ops = ast("ops").arr.map(formatOp)

    val funcSig = (List("(export \"run\")") ++ params ++ results).mkString(" ")
    val localsLine = locals.mkString(" ")
    val opsBody = ops.mkString("\n    ")
    val bodyLines = Seq(localsLine, opsBody).filter(_.nonEmpty).map("    " + _).mkString("\n")

    s"""(module
       |  (func $funcSig
       |${if bodyLines.nonEmpty then bodyLines + "\n" else ""}  )
       |)""".stripMargin

  private def formatOp(op: ujson.Value): String =
    op("op").str match
      case "local.get" => s"(local.get ${op("idx").num.toInt})"
      case "local.set" => s"(local.set ${op("idx").num.toInt})"
      case "local.tee" => s"(local.tee ${op("idx").num.toInt})"
      case "const"     => s"(${op("type").str}.const ${formatNum(op)})"
      case "add" | "sub" | "mul" | "div_s" | "div_u" =>
        val t = op("type").str
        s"($t.${op("op").str})"
      case other => throw new IllegalArgumentException(s"Unsupported op '$other'")

  private def formatNum(op: ujson.Value): String =
    if op("type").str.startsWith("i")
    then op("value").num.toLong.toString
    else op("value").num.toString
