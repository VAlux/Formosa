package entrypoint

import backend.go.GoBackend
import lang.*
import lang.compiler.BlockImplementations
import lang.compiler.BlockImplementations.{Outcome, Pending}
import lang.model.BlockKind
import _root_.verification.smt.Z3Verifier
import versioning.cas.{BlockStorage, CasRepository}

import java.io.IOException
import java.nio.charset.CharacterCodingException
import java.nio.file.{Files, Path}

private[entrypoint] object ImplementCommands:
  enum Response:
    case Listed(program: String, blocks: List[Pending], sources: ProgramSources)
    case Checked(outcomes: List[Outcome])

    def success: Boolean = this match
      case Listed(_, _, _)   => true
      case Checked(outcomes) => outcomes.forall(_.result.isRight)

  private def invalid(message: String) = Result.failure(DiagnosticDomain.compiling, message)

  private def source(value: String): Result[(String, String)] = value.split("=", 2) match
    case Array(name, file) if name.nonEmpty && file.nonEmpty =>
      try Right(name -> Files.readString(Path.of(file)))
      catch
        case _: CharacterCodingException => invalid(s"'$file' is not valid UTF-8")
        case _: IOException              => invalid(s"Could not read '$file' for block '$name'")
    case _ => invalid(s"Expected NAME=FILE, got '$value'")

  def run(baseDir: Path, options: CliContext.ImplementOptions): Result[Response] =
    val backend = GoBackend
    for
      _ <- if options.timeout > 0 then Right(())
        else Result.failure(DiagnosticDomain.verification, "--timeout must be positive")
      _ <- if options.verified && options.sources.isEmpty then invalid("--verified needs at least one NAME=FILE")
        else Right(())
      program <- PolicyCommands.parse(options.path)
      work = BlockImplementations(program, backend, BlockStorage(CasRepository(baseDir), backend))
      result <-
        if options.sources.isEmpty then work.pending.map(Response.Listed(options.path.toString, _, program.sources))
        else
          for
            sources <- Result.sequence(options.sources.map(source))
            outcomes <- work.store(sources, Option.when(options.verified)(new Z3Verifier(options.timeout)))
          yield Response.Checked(outcomes)
    yield result

private[entrypoint] object ImplementRenderer:
  import ImplementCommands.Response
  import ujson.{Arr, Obj, Str, Value}

  private def id(value: Any): String = value.toString.toLowerCase(java.util.Locale.ROOT)
  private def string(value: Option[String]): Value = value.fold[Value](ujson.Null)(Str(_))
  private def count(n: Int, noun: String): String = s"$n $noun${if n == 1 then "" else "s"}"

  private def kind(block: BlockDef): String = block.kind match
    case BlockKind.Function => if block.isEffect then "effect" else "block"
    case _                  => "asset"

  private def tests(block: BlockDef): List[(String, String)] =
    block.tests.map(test => test.name -> prompt.GoGenerationPrompt.renderTest(test).linesIterator.drop(1).map(_.trim).mkString("\n"))

  def text(result: Response): String = result match
    case Response.Listed(_, Nil, _) => "Every block has an implementation."
    case Response.Listed(_, blocks, _) =>
      blocks.map { item =>
        val block = item.block
        val contract = block.contract.requires.map(c => s"@requires ${c.expression}") ++
          block.contract.ensures.map(c => s"@ensures ${c.expression}")
        val sections = List(
          Some(s"${block.name} (${kind(block)}, ${id(item.state)})"),
          Some(item.description),
          Option.when(contract.nonEmpty)(contract.mkString("\n")),
          item.request.map(r => List(r.types, r.signature).filter(_.nonEmpty).mkString("\n\n")),
          Option.when(block.tests.nonEmpty)(tests(block).map((name, body) => s"test $name\n  ${body.replace("\n", "\n  ")}").mkString("\n"))
        ).flatten
        (sections.head +: sections.tail.map(indent)).mkString("\n\n")
      }.mkString("\n\n") + s"\n\n${count(blocks.size, "block")} to implement. " +
        "Store code with 'formosa implement program.fz NAME=FILE'."
    case Response.Checked(outcomes) =>
      outcomes.map { outcome =>
        val block = outcome.block
        outcome.result match
          case Right(stored) =>
            val proof = if stored.proven then ", contract proven" else ""
            val note = if block.kind == BlockKind.Function then s" (${count(block.tests.size, "test")} passed$proof)" else ""
            (s"✓ ${block.name} stored$note" :: outcome.warnings.map(w => s"  Warning. $w")).mkString("\n")
          case Left(failure) =>
            val location = failure.report.diagnostics.head.source.fold("")(s => s" (${s.path}:${s.line})")
            val messages = failure.report.diagnostics.map(_.message) ++
              failure.counterexample.toList.flatMap(_.toList.sorted.map((k, v) => s"$k = $v"))
            s"✗ ${block.name} rejected at ${id(failure.stage)}$location\n${indent(messages.distinct.mkString("\n"))}"
      }.mkString("\n")

  private def indent(text: String): String =
    text.linesIterator.map(line => if line.isBlank then "" else s"  $line").mkString("\n")

  def json(result: Response): String = (result match
    case Response.Listed(program, blocks, sources) =>
      Obj(
        "schemaVersion" -> 1,
        "program" -> program,
        "backend" -> GoBackend.id.value,
        "blocks" -> Arr.from(blocks.map(pending(_, sources)))
      )
    case Response.Checked(outcomes) => Obj("schemaVersion" -> 1, "results" -> Arr.from(outcomes.map(outcome)))
  ).render()

  def error(report: DiagnosticReport): String =
    Obj("schemaVersion" -> 1, "diagnostics" -> diagnostics(report)).render()

  private def diagnostics(report: DiagnosticReport): Arr = Arr.from(report.diagnostics.map { d =>
    Obj("message" -> d.message, "source" -> ReportRenderer.source(d.source))
  })

  private def pending(item: Pending, sources: ProgramSources): Obj =
    val block = item.block
    Obj(
      "name" -> block.name,
      "kind" -> kind(block),
      "state" -> id(item.state),
      "source" -> ReportRenderer.source(sources.blocks.get(block.name)),
      "description" -> item.description,
      "contentType" -> string(BlockKind.assetTarget(block.kind).map(_._1.mime)),
      "signature" -> string(item.request.map(_.signature)),
      "types" -> string(item.request.map(_.types)),
      "imports" -> Arr.from(item.request.toList.flatMap(_.imports)),
      "requires" -> Arr.from(block.contract.requires.map(_.expression)),
      "ensures" -> Arr.from(block.contract.ensures.map(_.expression)),
      "tests" -> Arr.from(tests(block).map((name, body) => Obj("name" -> name, "source" -> body))),
      "canVerify" -> item.canVerify,
      "previous" -> string(item.previous)
    )

  private def outcome(o: Outcome): Obj = o.result match
    case Right(stored) =>
      Obj(
        "name" -> o.block.name,
        "status" -> "stored",
        "testsPassed" -> o.block.tests.size,
        "proof" -> string(Option.when(stored.proven)("proven")),
        "ref" -> stored.ref,
        "warnings" -> Arr.from(o.warnings)
      )
    case Left(failure) =>
      Obj(
        "name" -> o.block.name,
        "status" -> "rejected",
        "stage" -> id(failure.stage),
        "diagnostics" -> diagnostics(failure.report),
        "failedTests" -> Arr.from(failure.examples.map { e =>
          Obj("test" -> e.test, "expect" -> e.assertion, "actual" -> string(e.actual), "expected" -> string(e.expected))
        }),
        "counterexample" -> failure.counterexample.fold[Value](ujson.Null)(values =>
          Obj.from(values.toList.sorted.map((name, value) => name -> Str(value))))
      )
