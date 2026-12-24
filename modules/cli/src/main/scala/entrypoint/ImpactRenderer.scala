package entrypoint

import lang.{DiagnosticRenderer, DiagnosticReport}
import lang.impact.*
import ujson.{Arr, Obj, Value}

object ImpactRenderer:
  private def optional(value: Option[String]): Value = value.fold[Value](ujson.Null)(ujson.Str(_))

  private def node(d: Declaration): Obj =
    Obj("id" -> d.id, "name" -> d.name, "kind" -> d.kind, "source" -> ReportRenderer.source(d.source))

  private def finding(f: Finding): Obj =
    val data = node(f.node)
    data("path") = Arr.from(f.path)
    data("reason") = f.reason
    data

  def json(r: ImpactReport): String =
    Obj(
      "schemaVersion" -> 1,
      "program" -> r.entry,
      "baseline" -> r.baseline,
      "complete" -> r.complete,
      "success" -> r.success,
      "library" -> r.library,
      "changes" -> Arr.from(r.changes.map { c =>
        val data = node(c.node)
        data("action") = c.action
        data("parts") = Arr.from(c.parts)
        data("addedVariants") = Arr.from(c.added)
        data("removedVariants") = Arr.from(c.removed)
        data
      }),
      "review" -> Arr.from(r.review.map(finding)),
      "tests" -> Arr.from(r.tests.map(finding)),
      "artifacts" -> Arr.from(
        r.artifacts.map(a =>
          Obj(
            "name" -> a.name,
            "definitionChanged" -> a.changed,
            "action" -> a.action,
            "state" -> a.state,
            "reason" -> a.reason,
            "verifiedAction" -> optional(a.verifiedAction),
            "evidence" -> optional(a.evidence),
            "evidenceReason" -> optional(a.evidenceReason)
          )
        )
      ),
      "proofs" -> Arr.from(r.proofs.map(finding)),
      "relink" -> r.relink.fold[Value](ujson.Null)(ujson.Bool(_)),
      "verification" -> r.verification.fold[Value](ujson.Null)(ReportRenderer.value),
      "diagnostics" -> Arr.from(
        r.diagnostics.map(d =>
          Obj("domain" -> d.domain.toString, "message" -> d.message, "source" -> ReportRenderer.source(d.source))
        )
      ),
      "summary" -> Obj(
        "changes" -> r.changes.size,
        "review" -> r.review.size,
        "tests" -> r.tests.size,
        "proofs" -> r.proofs.size,
        "regenerate" -> r.artifacts.count(_.action == "regenerate"),
        "reuse" -> r.artifacts.count(_.action == "reuse")
      )
    ).render()

  def text(r: ImpactReport): String =
    val lines = List.newBuilder[String]
    lines += s"Formosa Change Impact\n${r.entry}\nBaseline ${r.baseline}"
    def location(d: Declaration) = d.source.fold("")(s => s"  (${s.path}:${s.line})")
    def path(f: Finding) = f.path.map(_.dropWhile(_ != ':').drop(1)).mkString(" -> ")
    def section(title: String, rows: List[String]): Unit =
      if rows.nonEmpty then
        lines += s"\n$title"
        rows.foreach(row => lines += s"  $row")
    if !r.complete then lines += "Partial analysis. Verification and build predictions blocked by source errors."
    if r.library then lines += "Library entry. No executable build prediction."
    if r.changes.isEmpty && r.complete then lines += "No changes detected."
    section(
      "CHANGES",
      r.changes.map { c =>
        val variants = (c.added.map("+" + _) ++ c.removed.map("-" + _)).map(" " + _).mkString
        s"${c.action} ${c.node.kind} ${c.node.name} [${c.parts.mkString(", ")}]$variants${location(c.node)}"
      }
    )
    DiagnosticReport.fromSeq(r.diagnostics).foreach(d => lines += "\n" + DiagnosticRenderer.render(d))
    section("REVIEW", r.review.map(f => path(f) + location(f.node)))
    section("TESTS TO REVIEW (not executed)", r.tests.map(f => path(f) + location(f.node)))
    section("PROOFS TO RECHECK", r.proofs.map(f => s"${path(f)}  (${f.reason})${location(f.node)}"))
    section(
      "ARTIFACTS",
      r.artifacts.map { a =>
        val definition = if a.changed then "definition changed" else "definition unchanged"
        val verified = a.verifiedAction.fold("") { action =>
          s" | verified build $action (${a.evidenceReason.orElse(a.evidence).getOrElse("")})"
        }
        s"${a.name} — $definition, ${a.action} (${a.reason})$verified"
      }
    )
    r.relink.foreach(value => lines += (if value then "\nRelink required by changes." else "\nNo relink from changes."))
    r.verification.foreach(v => lines += "\n" + ReportRenderer.text(v))
    lines.result().mkString("\n")
