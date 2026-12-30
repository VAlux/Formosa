package lang

import lang.parser.{Parser, RawProgramDef}

import java.nio.file.{Path, Paths}
import scala.collection.mutable.ListBuffer
import scala.util.control.NonFatal

/** Loads a Formosa program from a .fz file, resolving all transitive `@import` directives into a single flat
  * [[ProgramDef]] that is then passed unchanged to the compilation pipeline.
  *
  * Handles:
  *   - Relative import paths (resolved against the importing file's directory)
  *   - Transitive imports (A imports B imports C)
  *   - Diamond imports (A imports B and C, both import D — D is included once)
  *   - Circular import detection (error)
  *   - Name conflicts across files, and two modules with one name (error)
  *
  * The `Main` flow of any imported file is silently excluded so a file can be used both stand-alone and as a library
  * without modification.
  */
object ImportResolver:

  private val emptyRaw = RawProgramDef(Nil, Nil, Nil, Nil)

  /** Loads the program at `entryFile`, resolving all transitive imports, and returns a fully merged and desugared
    * [[ProgramDef]] ready for compilation.
    */
  def load(entryFile: Path): Result[ProgramDef] =
    load(ImportSource.fromFile(entryFile))

  // ---------------------------------------------------------------------------

  def load(entrySource: ImportSource): Result[ProgramDef] =
    mergedSource(entrySource).flatMap(Parser.buildProgramDef)

  /** Impact analysis can still compare declarations when semantic checking rejects an edit. */
  private[lang] def mergedSource(entrySource: ImportSource): Result[RawProgramDef] =
    for
      src <- read(entrySource, None)
      parsed <- Parser.parseRaw(src, entrySource.displayPath)
      (imports, parsedLocalRaw) = parsed
      generated <- materializeGeneratedCallables(parsedLocalRaw, entrySource)
      localRaw <- linkImports(generated, imports, entrySource)
      initState = MergeState(emptyRaw, Set.empty)
      afterImports <- imports.foldLeft[Result[MergeState]](Right(initState)) { (stateResult, directive) =>
        stateResult.flatMap(state =>
          resolveImport(entrySource, directive).flatMap(incorporate(_, directive, visiting = Set(entrySource.id), state))
        )
      }
      _ <- checkConflicts(afterImports.raw, localRaw, entrySource.displayPath)
      merged = mergeRaw(localRaw, afterImports.raw)
    yield merged

  /** Recursively incorporates `file` and all its transitive imports into `state`.
    *
    * @param visiting
    *   the DFS stack of files currently being resolved (for cycle detection)
    * @param state
    *   accumulated raw definitions and the set of already-incorporated files
    */
  private def incorporate(
      source: ImportSource,
      importedFrom: ImportDirective,
      visiting: Set[String],
      state: MergeState
  ): Result[MergeState] =
    if state.includedFiles.contains(source.id) then return Right(state) // already incorporated — diamond import, skip

    if visiting.contains(source.id) then
      return Left(
        DiagnosticReport.one(
          Diagnostic(
            DiagnosticDomain.importing,
            s"Circular import detected: '${source.displayPath}' is already being loaded",
            Some(importedFrom.source)
          )
        )
      )

    for
      src <- read(source, Some(importedFrom.source))
      parsed <- Parser.parseRaw(src, source.displayPath)
      (importPaths, parsedLocalRaw) = parsed
      generated <- materializeGeneratedCallables(parsedLocalRaw, source)
      localRaw <- linkImports(generated, importPaths, source)
      localFiltered = excludeMain(localRaw)
      newVisiting = visiting + source.id
      afterTransitive <- importPaths.foldLeft[Result[MergeState]](Right(state)) { (stateResult, directive) =>
        stateResult.flatMap(current =>
          resolveImport(source, directive).flatMap(incorporate(_, directive, newVisiting, current))
        )
      }
      _ <- checkConflicts(afterTransitive.raw, localFiltered, source.displayPath)
    yield MergeState(
      // Flows are checked in dependency order. Preserve the existing order for declarations
      // including structs referenced across modules.
      raw = mergeRaw(afterTransitive.raw, localFiltered).copy(
        rawFlows = afterTransitive.raw.rawFlows ++ localFiltered.rawFlows
      ),
      includedFiles = afterTransitive.includedFiles + source.id
    )

  /** Records which files the source imports, so that names can be resolved after the merge. */
  private def linkImports(
      raw: RawProgramDef,
      imports: List[ImportDirective],
      source: ImportSource
  ): Result[RawProgramDef] =
    Result.sequence(imports.map(resolveImport(source, _).map(_.displayPath))).map { paths =>
      raw.copy(files = raw.files.map(_.copy(imports = paths)))
    }

  /** Returns `raw` with any `Main` flow removed. */
  private def excludeMain(raw: RawProgramDef): RawProgramDef =
    raw.copy(rawFlows = raw.rawFlows.filterNot(_.name.equalsIgnoreCase("Main")))

  /** Merges two [[RawProgramDef]]s, placing `incoming` definitions before `acc` so that dependencies (imported files)
    * appear earlier in the lists than the files that depend on them. This ordering is required by the incremental
    * flow-desugar pass in [[Parser.buildProgramDef]].
    */
  private def mergeRaw(acc: RawProgramDef, incoming: RawProgramDef): RawProgramDef =
    RawProgramDef(
      structs = incoming.structs ++ acc.structs,
      enums = incoming.enums ++ acc.enums,
      constants = incoming.constants ++ acc.constants,
      staticAssets = incoming.staticAssets ++ acc.staticAssets,
      builtins = incoming.builtins ++ acc.builtins,
      rawFlows = incoming.rawFlows ++ acc.rawFlows,
      assets = incoming.assets ++ acc.assets,
      derives = incoming.derives ++ acc.derives,
      sources = incoming.sources ++ acc.sources,
      files = incoming.files ++ acc.files
    )

  private def checkConflicts(existing: RawProgramDef, incoming: RawProgramDef, incomingPath: String): Result[Unit] =
    val existingStaticAssetNames = existing.staticAssets.map(_.name).toSet
    val existingBuiltinNames = existing.builtins.map(_.name).toSet
    val existingFlowNames = existing.rawFlows.map(_.name).toSet
    val existingStructNames = existing.structs.map(_.name).toSet
    val existingGeneratedNames =
      (existing.assets.map(_.name) ++ existing.derives.flatMap(
        _.generatedNames
      )).toSet
    val diagnostics = ListBuffer.empty[Diagnostic]

    for
      header <- incoming.files.flatMap(_.module)
      other <- existing.files.find(_.module.exists(_.name == header.name))
    do
      diagnostics += Diagnostic(
        DiagnosticDomain.importing,
        s"Two modules have the name '${header.name}': '$incomingPath' and '${other.path}'",
        Some(header.source)
      )
    // Every declaration would clash as well.
    if diagnostics.nonEmpty then return Result.fromDiagnostics(diagnostics.toList, ())

    incoming.staticAssets.foreach { b =>
      if existingStaticAssetNames.contains(b.name) || existingBuiltinNames.contains(b.name) || existingFlowNames.contains(
          b.name
        ) || existingGeneratedNames.contains(b.name)
      then diagnostics += Diagnostic(
        DiagnosticDomain.importing,
        s"Name conflict: static asset '${b.name}' from '$incomingPath' is already defined",
        incoming.sources.staticAssets.get(b.name)
      )
    }
    incoming.builtins.foreach { b =>
      if existingBuiltinNames.contains(b.name) || existingStaticAssetNames.contains(b.name) || existingFlowNames.contains(
          b.name
        ) || existingGeneratedNames.contains(b.name)
      then diagnostics += Diagnostic(
        DiagnosticDomain.importing,
        s"Name conflict: builtin '${b.name}' from '$incomingPath' is already defined",
        incoming.sources.builtins.get(b.name)
      )
    }
    incoming.rawFlows.foreach { f =>
      if existingFlowNames.contains(f.name) || existingStaticAssetNames.contains(f.name) || existingBuiltinNames.contains(
          f.name
        ) || existingGeneratedNames.contains(f.name)
      then diagnostics += Diagnostic(
        DiagnosticDomain.importing,
        s"Name conflict: flow '${f.name}' from '$incomingPath' is already defined",
        incoming.sources.flows.get(f.name)
      )
    }
    incoming.structs.foreach { s =>
      if existingStructNames.contains(s.name) then
        diagnostics += Diagnostic(
          DiagnosticDomain.importing,
          s"Name conflict: struct '${s.name}' from '$incomingPath' is already defined",
          incoming.sources.structs.get(s.name)
        )
    }
    (incoming.assets.map(_.name) ++ incoming.derives.flatMap(_.generatedNames))
      .foreach { name =>
        if existingGeneratedNames.contains(name) || existingStaticAssetNames.contains(name) || existingBuiltinNames.contains(
            name
          ) || existingFlowNames.contains(name)
        then diagnostics += Diagnostic(
          DiagnosticDomain.importing,
          s"Name conflict: generated callable '$name' from '$incomingPath' is already defined",
          incoming.sources.generatedCallables.get(name)
        )
      }

    Result.fromDiagnostics(diagnostics.toList, ())

  private def materializeGeneratedCallables(raw: RawProgramDef, source: ImportSource): Result[RawProgramDef] =
    val (inline, imported) = raw.assets.partition(_.content.isDefined)
    val assetResults = imported.map(asset =>
      readGeneratedFile(source, asset.path, raw.sources.generatedCallables.get(asset.name)).map(content =>
        asset.copy(content = Some(content))
      )
    )
    for
      assets <- Result.sequence(assetResults)
    yield
      val files = imported.flatMap { asset =>
        raw.sources.generatedCallables.get(asset.name).map { directive =>
          asset.name -> SourceRef(Paths.get(directive.path).resolveSibling(asset.path).normalize().toString, 1)
        }
      }
      raw.copy(assets = assets ++ inline, sources = raw.sources.copy(contents = raw.sources.contents ++ files))

  private def readGeneratedFile(source: ImportSource, rawPath: String, sourceRef: Option[SourceRef]): Result[String] =
    try
      val content = source.readRelativeText(rawPath)
      if content.exists(_ == '\u0000') then
        Result.failure(DiagnosticDomain.importing, s"Generated web asset '$rawPath' contains a NUL byte", sourceRef)
      else Right(content)
    catch
      case NonFatal(error) =>
        Left(
          DiagnosticReport.one(
            Diagnostic(
              DiagnosticDomain.importing,
              Option(error.getMessage).getOrElse(s"Failed to read generated web asset '$rawPath'"),
              sourceRef
            )
          )
        )

  private def read(source: ImportSource, importSource: Option[SourceRef]): Result[String] =
    try
      if !source.displayPath.endsWith(".fz") then sys.error(Parser.extensionError(source.displayPath))
      Right(source.readText())
    catch
      case NonFatal(error) =>
        Left(
          DiagnosticReport.one(
            Diagnostic(
              DiagnosticDomain.importing,
              Option(error.getMessage).getOrElse(s"Failed to read '${source.displayPath}'"),
              importSource.orElse(Some(SourceRef(source.displayPath, 1)))
            )
          )
        )

  private def resolveImport(source: ImportSource, directive: ImportDirective): Result[ImportSource] =
    try Right(source.resolveImport(directive.path))
    catch
      case NonFatal(error) =>
        Left(
          DiagnosticReport.one(
            Diagnostic(
              DiagnosticDomain.importing,
              Option(error.getMessage).getOrElse(s"Failed to resolve import '${directive.path}'"),
              Some(directive.source)
            )
          )
        )

  private case class MergeState(raw: RawProgramDef, includedFiles: Set[String])
