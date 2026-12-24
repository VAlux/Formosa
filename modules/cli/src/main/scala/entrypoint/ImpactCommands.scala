package entrypoint

import backend.go.GoBackend
import entrypoint.CliContext.{ImpactOptions, ReportOptions}
import lang.*
import lang.impact.*
import versioning.cas.{BlockStorage, CasRepository, ProofContext}
import _root_.verification.smt.Z3Verifier
import java.nio.file.{Files, Path}

private[entrypoint] object ImpactCommands:
  private val root = Path.of(".")

  def snapshot(base: Path)(file: Path, output: Option[Path]): Result[Unit] =
    val storage = BlockStorage(CasRepository(base), GoBackend)
    for
      data <- ProgramDependencies.read(file, root, GoBackend, storage, new Z3Verifier())
      _ <- data.program
      snapshot = data.snapshot
      path = output.getOrElse(ProgramSnapshot.defaultPath(base, snapshot.entry))
      _ <-
        if output.nonEmpty && Files.exists(path) && Files.size(path) > 0 then
          ProgramSnapshot.load(path, snapshot.entry, snapshot.backend).map(_ => ())
        else Right(())
      _ <- ProgramSnapshot.save(snapshot, path)
    yield println(s"Saved snapshot for ${snapshot.entry} to $path")

  def impact(base: Path, options: ImpactOptions): Result[ImpactReport] =
    val storage = BlockStorage(CasRepository(base), GoBackend)
    val seconds = options.timeout.getOrElse(10)
    if !options.recheck && (options.timeout.isDefined || options.proofs.isDefined) then
      return Result.failure(DiagnosticDomain.verification, "--timeout and --proofs require --recheck")
    if seconds <= 0 then return Result.failure(DiagnosticDomain.verification, "--timeout must be positive")
    val entry = ProgramSnapshot.relative(options.path, root)
    val path = options.baseline.getOrElse(ProgramSnapshot.defaultPath(base, entry))
    // Configuration fingerprints an available binary locally. Only --recheck can run it.
    val automatic = new Z3Verifier(seconds)
    for
      before <- ProgramSnapshot.load(path, entry, GoBackend.id.value)
      current <- ProgramDependencies.read(options.path, root, GoBackend, storage, automatic)
      context = new ProofContext(automatic)
      result = ImpactAnalyzer.compare(path.toString, before, current, GoBackend, storage, context)
      report <- current.program match
        case Right(program) if options.recheck =>
          val settings = ReportOptions(options.path, seconds, options.proofs, options.json, Nil)
          val verifier = Main.reportVerifier(automatic, options.proofs, seconds)
          Main
            .guarantees(program, settings, verifier, storage.inspectEvidence(_, program.structs, context), result.library)
            .map(checked => result.copy(verification = Some(checked)))
        case _ => Right(result)
    yield report
