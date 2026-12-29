package lang

import scala.collection.mutable.ListBuffer

enum DiagnosticDomain derives CanEqual:
  case parsing
  case importing
  case normalizing
  case compiling
  case linking
  case verification
  case testing
  case internal

final case class SourceRef(
    path: String,
    line: Int,
    column: Option[Int] = None,
    snippet: Option[String] = None
)

final case class DiagnosticDetail(title: String, content: String)

final case class Diagnostic(
    domain: DiagnosticDomain,
    message: String,
    source: Option[SourceRef] = None,
    detailBlocks: Vector[DiagnosticDetail] = Vector.empty
)

final case class DiagnosticReport private (diagnostics: Vector[Diagnostic]):
  require(diagnostics.nonEmpty, "DiagnosticReport must contain at least one diagnostic")

  def withFallbackSource(source: Option[SourceRef]): DiagnosticReport =
    copy(diagnostics = diagnostics.map(d => d.copy(source = d.source.orElse(source))))

  def ++(other: DiagnosticReport): DiagnosticReport =
    DiagnosticReport(diagnostics ++ other.diagnostics)

object DiagnosticReport:
  def one(diagnostic: Diagnostic): DiagnosticReport = DiagnosticReport(Vector(diagnostic))

  def fromSeq(diagnostics: Seq[Diagnostic]): Option[DiagnosticReport] =
    Option.when(diagnostics.nonEmpty)(DiagnosticReport(diagnostics.toVector))

type Result[+A] = Either[DiagnosticReport, A]

object Result:
  def success[A](value: A): Result[A] = Right(value)

  def failure(diagnostic: Diagnostic): Result[Nothing] = Left(DiagnosticReport.one(diagnostic))

  def failure(domain: DiagnosticDomain, message: String, source: Option[SourceRef] = None): Result[Nothing] =
    failure(Diagnostic(domain, message, source))

  def fromDiagnostics[A](diagnostics: Seq[Diagnostic], value: => A): Result[A] =
    DiagnosticReport.fromSeq(diagnostics) match
      case Some(report) => Left(report)
      case None         => Right(value)

  def sequence[A](results: Iterable[Result[A]]): Result[List[A]] =
    val values = ListBuffer.empty[A]
    val diagnostics = ListBuffer.empty[Diagnostic]
    results.foreach {
      case Right(value) => values += value
      case Left(report) => diagnostics ++= report.diagnostics
    }
    DiagnosticReport.fromSeq(diagnostics.toList) match
      case Some(report) => Left(report)
      case None         => Right(values.toList)

  def combine(results: Iterable[Result[?]]): Result[Unit] =
    sequence(results.map(_.map(_ => ()))).map(_ => ())

final case class ImportDirective(path: String, source: SourceRef)

final case class ProgramSources(
    structs: Map[String, SourceRef] = Map.empty,
    staticAssets: Map[String, SourceRef] = Map.empty,
    builtins: Map[String, SourceRef] = Map.empty,
    generatedCallables: Map[String, SourceRef] = Map.empty,
    flows: Map[String, SourceRef] = Map.empty,
    tests: Map[(String, String), SourceRef] = Map.empty,
    enums: Map[String, SourceRef] = Map.empty,
    contents: Map[String, SourceRef] = Map.empty
):
  /** Position in the literal content of an asset. `contents` has the first line, and its column when it's indented. */
  def inContent(name: String, content: String, offset: Int): Option[SourceRef] =
    contents.get(name).map { first =>
      val before = content.take(offset)
      val line = before.count(_ == '\n')
      val indent = first.column.getOrElse(1) - 1
      SourceRef(
        first.path,
        first.line + line,
        Some(indent + before.length - before.lastIndexOf('\n')),
        content.linesIterator.drop(line).nextOption().map(" " * indent + _)
      )
    }

  def ++(other: ProgramSources): ProgramSources =
    ProgramSources(
      structs = structs ++ other.structs,
      staticAssets = staticAssets ++ other.staticAssets,
      builtins = builtins ++ other.builtins,
      generatedCallables = generatedCallables ++ other.generatedCallables,
      flows = flows ++ other.flows,
      tests = tests ++ other.tests,
      enums = enums ++ other.enums,
      contents = contents ++ other.contents
    )

  def callable(ownerKind: String, ownerName: String): Option[SourceRef] =
    ownerKind match
      case "Static asset" => staticAssets.get(ownerName)
      case "Builtin"      => builtins.get(ownerName)
      case "Generated"    => generatedCallables.get(ownerName)
      case "Flow"         => flows.get(ownerName)
      case _              => None

  def callable(name: String): Option[SourceRef] =
    staticAssets.get(name).orElse(builtins.get(name)).orElse(generatedCallables.get(name)).orElse(flows.get(name))

object ProgramSources:
  val empty: ProgramSources = ProgramSources()

object DiagnosticRenderer:
  def render(report: DiagnosticReport): String =
    val diagnostics = report.diagnostics
    val summary =
      if diagnostics.size == 1 then "1 diagnostic"
      else s"${diagnostics.size} diagnostics"

    (summary +: diagnostics.map(renderDiagnostic)).mkString("\n\n")

  private def renderDiagnostic(diagnostic: Diagnostic): String =
    val location = diagnostic.source match
      case Some(source) =>
        val columnSuffix = source.column.fold("")(column => s":$column")
        s"${source.path}:${source.line}$columnSuffix"
      case None =>
        "<unknown>"

    val snippetLines = diagnostic.source.flatMap(_.snippet).toList.flatMap { snippet =>
      val caret = diagnostic.source.flatMap(_.column).map { column =>
        val width =
          if diagnostic.domain == DiagnosticDomain.verification then (snippet.stripTrailing.length - column + 1).max(1)
          else 1
        " " * (column - 1) + "^" * width
      }
      snippet :: caret.toList
    }

    val detailLines = diagnostic.detailBlocks.toList.flatMap { detail =>
      val indented = detail.content.linesIterator.map("  " + _).mkString("\n")
      List(s"${detail.title}:", indented)
    }

    (List(s"[${diagnostic.domain.toString}] $location ${diagnostic.message}") ++ snippetLines ++ detailLines)
      .mkString("\n")
