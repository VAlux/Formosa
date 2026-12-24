package entrypoint

import lang.*
import lang.backend.{GeneratedFile, LanguageBackend, PolicyBundle, PolicyExports}
import lang.parser.Parser
import java.nio.file.{Files, LinkOption, Path}

private[entrypoint] object PolicyCommands:
  private def invalid(message: String) = Result.failure(DiagnosticDomain.compiling, message)

  def parse(path: Path): Result[ProgramDef] =
    Main.validateProgramPath(path) match
      case Left(error) => invalid(error)
      case Right(file) => Parser.parseProgramDef(file)

  private def replacement(values: List[String]): Result[Option[(String, GeneratedFile)]] = values match
    case Nil => Right(None)
    case List(value) =>
      value.split("=", 2) match
        case Array(owner, input) if owner.nonEmpty && input.nonEmpty =>
          val file = Path.of(input)
          if !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) then invalid(s"Invalid replacement file '$input'")
          else Right(Some(owner -> GeneratedFile(file.getFileName.toString, Files.readString(file))))
        case _ => invalid("Expected --replace CALLABLE=PATH")
    case _ => invalid("Only one --replace is supported per policy")

  def run(base: Path, options: CliContext.ExportOptions, resolve: String => Result[LanguageBackend]): Result[Unit] =
    def select(program: ProgramDef): Result[PolicyBundle] =
      (options.from, options.backend, options.flow, options.name) match
        case (Some(dir), None, None, None) if options.replacements.isEmpty =>
          PolicyExports.open(program, dir, resolve)
        case (Some(_), _, _, _) => invalid("--from cannot be combined with new export selections")
        case (None, Some(id), Some(root), Some(name)) =>
          for
            backend <- resolve(id)
            input <- replacement(options.replacements)
            bundle <- PolicyExports.prepare(program, backend, base, root, name, input)
          yield bundle
        case _ => invalid("Provide --backend, --flow and --name, or restore with --from")

    for
      program <- parse(options.path)
      bundle <- select(program)
      _ <- PolicyExports.publish(bundle, options.output)
    yield
      val id = bundle.identity
      println(s"Exported ${id.root} to ${options.output} (${id.backend}, ${bundle.selection.examples.size} examples)")
      println(s"sha256:${id.digest}")
