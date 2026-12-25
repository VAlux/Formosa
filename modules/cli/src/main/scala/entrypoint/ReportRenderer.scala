package entrypoint

import lang.{DiagnosticReport, DiagnosticRenderer, Port, SourceRef}
import lang.verification.*
import ujson.{Arr, Obj, Str, Value}

import java.util.Locale

object ReportRenderer:
  private def id(value: scala.reflect.Enum): String = value.toString.toLowerCase(Locale.ROOT)

  def text(report: GuaranteeReport): String =
    val lines = List.newBuilder[String]
    lines += "Formosa Guarantee Report"
    lines += report.program
    report.exported.foreach { e =>
      lines += s"Export ${e.backend} / ${e.name} / ${e.root}  sha256:${e.digest}"
    }
    for c <- report.callables do
      lines += ""
      lines += f"  ${c.status.toString.toUpperCase(Locale.ROOT)}%-14s${c.signature}"
      def detail(line: String): Unit = lines += s"                $line"
      if report.exported.nonEmpty || c.origin == "supplied" then detail(s"Implementation: ${c.origin}")
      if c.status == GuaranteeStatus.Trusted then detail(s"Trusted ${c.origin} implementation")
      if c.effects.nonEmpty then detail(s"Effects: ${c.effects.mkString(", ")}")
      if c.dependencies.nonEmpty then detail(s"Dependencies: ${c.dependencies.mkString(", ")}")
      if c.assumptions.nonEmpty then detail(s"Assumes: ${c.assumptions.mkString(", ")}")
      for p <- c.properties if p.kind != PropertyKind.Consistency || p.outcome != PropertyOutcome.Proven do
        val prefix = p.outcome match
          case PropertyOutcome.Required     => "Requires"
          case PropertyOutcome.Proven       => "✓"
          case PropertyOutcome.Assumed      => "Assumed"
          case PropertyOutcome.Unchecked    => "Unchecked"
          case PropertyOutcome.Failed       => "Failed"
          case PropertyOutcome.Inconclusive => "Inconclusive"
        val explicit = p.explicitProof.fold("")(name => s" (@proof $name)")
        detail(s"$prefix ${p.description}$explicit")
      c.proof.foreach { proof =>
        proof.replay match
          case Some(PropertyOutcome.Proven) => detail("Implementation proof replayed successfully")
          case Some(outcome)                => detail(s"Implementation proof replay ${id(outcome)}")
          case None =>
            proof.state.foreach { state =>
              val reason = proof.explanation.fold("")(s => s" ($s)")
              detail(s"No matching implementation proof: ${id(state)}$reason")
            }
      }
      if c.tests.names.nonEmpty then
        val result =
          if !c.tests.confirmed then "declared, execution unconfirmed"
          else if report.exported.nonEmpty then "passed during export"
          else "passed during generation"
        val count = c.tests.names.size
        val noun = if count == 1 then "test" else "tests"
        detail(s"$count $noun $result: ${c.tests.names.mkString(", ")}")

    lines += "\nSummary"
    lines += f"  ${"Reachable callables"}%-24s${report.callables.size}"
    for status <- GuaranteeStatus.values do lines += f"  ${status.toString}%-24s${report.summary(status)}"

    if report.requirements.nonEmpty then
      lines += "\nRequired proofs"
      for req <- report.requirements do lines += req.reason.fold(s"  ✓ ${req.name}")(reason => s"  ✗ $reason")
    DiagnosticReport.fromSeq(report.diagnostics).foreach(d => lines += s"\n${DiagnosticRenderer.render(d)}")
    lines += "\nTrusted infrastructure"
    lines += s"  ${report.trustedInfrastructure.mkString(", ")}"
    lines.result().mkString("\n")

  private def string(value: Option[String]): Value = value.fold[Value](ujson.Null)(Str(_))

  private[entrypoint] def source(location: Option[SourceRef]): Value = location match
    case None => ujson.Null
    case Some(s) =>
      Obj("path" -> s.path, "line" -> s.line, "column" -> s.column.fold[Value](ujson.Null)(n => ujson.Num(n)))

  private def port(p: Port): Obj = Obj("name" -> p.name, "type" -> p.tpe.render)

  private def property(p: PropertyReport): Obj =
    // Decimal strings preserve all signed 64-bit observations for clients using IEEE 754 numbers.
    val values = p.counterexample.map(v => Obj.from(v.toList.sortBy(_._1).map((name, value) => name -> Str(value))))
    Obj(
      "kind" -> id(p.kind),
      "description" -> p.description,
      "outcome" -> id(p.outcome),
      "source" -> source(p.source),
      "explicitProof" -> string(p.explicitProof),
      "counterexample" -> values.getOrElse[Value](ujson.Null),
      "message" -> string(p.message)
    )

  private def callable(c: CallableReport): Obj = Obj(
    "name" -> c.name,
    "kind" -> c.kind,
    "signature" -> c.signature,
    "inputs" -> Arr.from(c.inputs.map(port)),
    "output" -> port(c.output),
    "source" -> source(c.source),
    "effects" -> Arr.from(c.effects),
    "dependencies" -> Arr.from(c.dependencies),
    "origin" -> c.origin,
    "status" -> id(c.status),
    "assumptions" -> Arr.from(c.assumptions),
    "properties" -> Arr.from(c.properties.map(property)),
    "proof" -> c.proof.fold[Value](ujson.Null)(p =>
      Obj(
        "method" -> p.method,
        "state" -> string(p.state.map(id)),
        "explanation" -> string(p.explanation),
        "replay" -> string(p.replay.map(id))
      )
    ),
    "tests" -> Obj(
      "names" -> Arr.from(c.tests.names),
      "count" -> c.tests.names.size,
      "confirmed" -> c.tests.confirmed,
      "harness" -> string(c.tests.harness.map(id))
    )
  )

  def json(report: GuaranteeReport): String = value(report).render()

  private[entrypoint] def value(report: GuaranteeReport): Obj =
    val counts = Obj("reachable" -> report.callables.size)
    GuaranteeStatus.values.foreach(status => counts(id(status)) = report.summary(status))
    val rendered = Obj(
      "schemaVersion" -> 1,
      "program" -> report.program,
      "summary" -> counts,
      "callables" -> Arr.from(report.callables.map(callable)),
      "trustedInfrastructure" -> Arr.from(report.trustedInfrastructure),
      "diagnostics" -> Arr.from(report.diagnostics.map { d =>
        Obj(
          "domain" -> d.domain.toString,
          "message" -> d.message,
          "source" -> source(d.source),
          "details" -> Arr.from(d.detailBlocks.map(b => Obj("title" -> b.title, "content" -> b.content)))
        )
      }),
      "requirements" -> Arr.from(report.requirements.map { r =>
        Obj("name" -> r.name, "satisfied" -> r.satisfied, "reason" -> string(r.reason))
      }),
      "success" -> report.success
    )
    report.exported.foreach { e =>
      rendered("schemaVersion") = 2
      rendered("export") = Obj("backend" -> e.backend, "name" -> e.name, "root" -> e.root,
        "digest" -> e.digest, "replaced" -> string(e.replaced))
    }
    rendered
