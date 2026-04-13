package lang

import lang.parser.{Parser, RawProgramDef}

import java.nio.file.Path

/** Loads a Formosa program from a markdown file, resolving all transitive `@import` directives into a single flat
  * [[ProgramDef]] that is then passed unchanged to the compilation pipeline.
  *
  * Handles:
  *   - Relative import paths (resolved against the importing file's directory)
  *   - Transitive imports (A imports B imports C)
  *   - Diamond imports (A imports B and C, both import D — D is included once)
  *   - Circular import detection (error)
  *   - Name conflicts across files (error)
  *
  * The `Main` flow of any imported file is silently excluded so a file can be used both stand-alone and as a library
  * without modification.
  */
object ImportResolver:

  private val emptyRaw = RawProgramDef(Nil, Nil, Nil, Nil)

  /** Loads the program at `entryFile`, resolving all transitive imports, and returns a fully merged and desugared
    * [[ProgramDef]] ready for compilation.
    */
  def load(entryFile: Path): ProgramDef =
    load(ImportSource.fromFile(entryFile))

  // ---------------------------------------------------------------------------

  private[lang] def load(entrySource: ImportSource): ProgramDef =
    val src = entrySource.readText()
    val (importPaths, localRaw) = Parser.parseRaw(src)

    // Incorporate all imports (depth-first, Main excluded from each).
    // The entry file is in `visiting` so a back-edge to it is detected as a cycle.
    // It is NOT in `includedFiles` yet — that set only tracks files whose defs have been merged.
    val initState = MergeState(emptyRaw, Set.empty)
    val afterImports = importPaths.foldLeft(initState) { (state, rawPath) =>
      incorporate(entrySource.resolveImport(rawPath), visiting = Set(entrySource.id), state)
    }

    checkConflicts(afterImports.raw, localRaw, entrySource.displayPath)
    // Imported defs come first so local flows can reference imported blocks/flows during desugar.
    val merged = mergeRaw(localRaw, afterImports.raw)
    Parser.buildProgramDef(merged)

  /** Recursively incorporates `file` and all its transitive imports into `state`.
    *
    * @param visiting
    *   the DFS stack of files currently being resolved (for cycle detection)
    * @param state
    *   accumulated raw definitions and the set of already-incorporated files
    */
  private def incorporate(source: ImportSource, visiting: Set[String], state: MergeState): MergeState =
    if state.includedFiles.contains(source.id) then return state // already incorporated — diamond import, skip

    if visiting.contains(source.id) then
      sys.error(s"Circular import detected: '${source.displayPath}' is already being loaded")

    val src = source.readText()
    val (importPaths, localRaw) = Parser.parseRaw(src)
    val localFiltered = excludeMain(localRaw)
    val newVisiting = visiting + source.id

    // Depth-first: resolve this file's own imports before adding its definitions,
    // so transitive dependencies are merged before the files that depend on them.
    val afterTransitive = importPaths.foldLeft(state) { (s, rawPath) =>
      incorporate(source.resolveImport(rawPath), newVisiting, s)
    }

    checkConflicts(afterTransitive.raw, localFiltered, source.displayPath)
    MergeState(
      raw = mergeRaw(afterTransitive.raw, localFiltered),
      includedFiles = afterTransitive.includedFiles + source.id
    )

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
      blocks = incoming.blocks ++ acc.blocks,
      builtins = incoming.builtins ++ acc.builtins,
      rawFlows = incoming.rawFlows ++ acc.rawFlows
    )

  /** Errors on the first duplicate block, flow, or struct name found between `existing` and `incoming`. */
  private def checkConflicts(existing: RawProgramDef, incoming: RawProgramDef, incomingPath: String): Unit =
    val existingBlockNames = existing.blocks.map(_.name).toSet
    val existingBuiltinNames = existing.builtins.map(_.name).toSet
    val existingFlowNames = existing.rawFlows.map(_.name).toSet
    val existingStructNames = existing.structs.map(_.name).toSet

    incoming.blocks.foreach { b =>
      if existingBlockNames.contains(b.name) || existingBuiltinNames.contains(b.name) || existingFlowNames.contains(
          b.name
        )
      then sys.error(s"Name conflict: block '${b.name}' from '$incomingPath' is already defined")
    }
    incoming.builtins.foreach { b =>
      if existingBuiltinNames.contains(b.name) || existingBlockNames.contains(b.name) || existingFlowNames.contains(
          b.name
        )
      then sys.error(s"Name conflict: builtin '${b.name}' from '$incomingPath' is already defined")
    }
    incoming.rawFlows.foreach { f =>
      if existingFlowNames.contains(f.name) || existingBlockNames.contains(f.name) || existingBuiltinNames.contains(
          f.name
        )
      then sys.error(s"Name conflict: flow '${f.name}' from '$incomingPath' is already defined")
    }
    incoming.structs.foreach { s =>
      if existingStructNames.contains(s.name) then
        sys.error(s"Name conflict: struct '${s.name}' from '$incomingPath' is already defined")
    }

  private case class MergeState(raw: RawProgramDef, includedFiles: Set[String])
