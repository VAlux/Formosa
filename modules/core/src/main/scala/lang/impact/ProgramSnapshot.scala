package lang.impact

import lang.*
import java.nio.file.{Files, Path, StandardCopyOption}
import versioning.Fingerprint.digest
import scala.util.control.NonFatal
import ujson.{Arr, Obj, Value}

/** Keys are namespaced by type, callable or named test. Edges point from consumer to dependency. */
final case class Declaration(
    id: String,
    kind: String,
    source: Option[SourceRef],
    parts: Map[String, String],
    edges: Map[String, List[String]] = Map.empty,
    variants: List[String] = Nil,
    matches: List[List[String]] = Nil,
    enumInputs: List[String] = Nil,
    reachable: Boolean = false,
    generation: Option[String] = None,
    artifact: Option[String] = None,
    proof: Option[String] = None
):
  def name: String = id.dropWhile(_ != ':').drop(1)
  def contracted: Boolean = parts.contains("contract")

final case class ProgramSnapshot(
    entry: String,
    backend: String,
    declarations: List[Declaration],
    raw: Map[String, String]
):
  lazy val index = declarations.map(d => d.id -> d).toMap
  def library: Boolean = !declarations.exists(d => d.kind == "flow" && d.name.equalsIgnoreCase("Main"))

object ProgramSnapshot:
  private val version = 1

  def relative(path: Path, root: Path): String =
    root.toAbsolutePath.normalize.relativize(path.toAbsolutePath.normalize).toString.replace('\\', '/')

  def defaultPath(base: Path, entry: String): Path = base.resolve("snapshots").resolve(digest(entry) + ".json")

  private def fields(values: Map[String, String]): Obj = Obj.from(values.toList.sorted.map((k, v) => k -> ujson.Str(v)))

  private def optional(value: Option[String]): Value = value.fold[Value](ujson.Null)(ujson.Str(_))

  private def encode(d: Declaration): Obj =
    Obj(
      "id" -> d.id,
      "kind" -> d.kind,
      "reachable" -> d.reachable,
      "source" -> d.source.fold[Value](ujson.Null)(s => Obj("path" -> s.path, "line" -> s.line)),
      "parts" -> fields(d.parts),
      "edges" -> Obj.from(d.edges.toList.sortBy(_._1).map((k, v) => k -> Arr.from(v))),
      "variants" -> Arr.from(d.variants),
      "matches" -> Arr.from(d.matches.map(xs => Arr.from(xs))),
      "enumInputs" -> Arr.from(d.enumInputs),
      "generation" -> optional(d.generation),
      "artifact" -> optional(d.artifact),
      "proof" -> optional(d.proof)
    )

  private def strings(v: Value): List[String] = v.arr.map(_.str).toList
  private def hashes(v: Value): Map[String, String] = v.obj.iterator.map((k, h) => k -> h.str).toMap

  private def decode(v: Value): Declaration =
    val source = v("source")
    Declaration(
      v("id").str,
      v("kind").str,
      Option.unless(source.isNull)(SourceRef(source("path").str, source("line").num.toInt)),
      hashes(v("parts")),
      v("edges").obj.iterator.map((k, a) => k -> strings(a)).toMap,
      strings(v("variants")),
      v("matches").arr.map(strings).toList,
      strings(v("enumInputs")),
      v("reachable").bool,
      v("generation").strOpt,
      v("artifact").strOpt,
      v("proof").strOpt
    )

  def save(snapshot: ProgramSnapshot, path: Path): Result[Unit] =
    try
      val data = Obj(
        "schemaVersion" -> version,
        "entry" -> snapshot.entry,
        "backend" -> snapshot.backend,
        "declarations" -> Arr.from(snapshot.declarations.map(encode)),
        "raw" -> fields(snapshot.raw)
      )
      data("checksum") = digest(data.render())
      val parent = Files.createDirectories(path.toAbsolutePath.getParent)
      val tmp = Files.createTempFile(parent, ".snapshot-", ".tmp")
      try {
        Files.writeString(tmp, data.render(indent = 2))
        Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        Right(())
      } finally Files.deleteIfExists(tmp)
    catch
      case NonFatal(e) => Result.failure(DiagnosticDomain.compiling, s"Cannot save snapshot '$path': ${e.getMessage}")

  def load(path: Path, entry: String, backend: String): Result[ProgramSnapshot] =
    def invalid(reason: String) =
      Result.failure(DiagnosticDomain.compiling, s"$reason snapshot '$path'. Run formosa snapshot $entry.")
    try
      if Files.notExists(path) then invalid("Missing")
      else
        val data = ujson.read(Files.readString(path))
        if data("schemaVersion").num != version || data("backend").str != backend || data("entry").str != entry then
          invalid("Incompatible")
        else
          val checksum = data.obj.remove("checksum").get.str
          if checksum != digest(data.render()) then invalid("Corrupt")
          else Right(ProgramSnapshot(entry, backend, data("declarations").arr.map(decode).toList, hashes(data("raw"))))
    catch case NonFatal(_) => invalid("Unreadable or malformed")
