package lang

import lang.model.flow.OrderedFlow
import lang.model.{AssetReferences, BlockDef, BlockKind, BuiltinDef}

import scala.collection.mutable

final case class ProgramTrace(
    blocks: Map[String, BlockDef],
    builtins: Map[String, BuiltinDef],
    flows: Map[String, OrderedFlow]
)

object ProgramTrace:

  /** Returns the transitive set of blocks, builtins, and non-Main flows reachable from Main. */
  def from(program: ProgramDef): Result[ProgramTrace] =
    program.orderedFlows.find(_.name.equalsIgnoreCase("Main")) match
      case None =>
        Left(
          DiagnosticReport.one(
            Diagnostic(
              DiagnosticDomain.compiling,
              "No MAIN flow found — add a 'flow Main(...)' section"
            )
          )
        )
      case Some(mainFlow) =>
        val trace = fromRoots(program, List(mainFlow))
        Right(trace.copy(flows = trace.flows - mainFlow.name))

  /** Shared by application reachability and verification of library contracts. Includes the roots. */
  private[lang] def fromRoots(program: ProgramDef, roots: List[OrderedFlow]): ProgramTrace =
    val allFlowDefs = program.orderedFlows
      .filterNot(_.name.equalsIgnoreCase("Main"))
      .map(flow => flow.name -> flow)
      .toMap

    val blockDefs = program.blocks.map(block => block.name -> block).toMap
    val builtinDefs = program.builtins.map(builtin => builtin.name -> builtin).toMap

    val seenFlows = mutable.LinkedHashMap.empty[String, OrderedFlow]
    val queue = mutable.Queue.from(roots)

    while queue.nonEmpty do
      val flow = queue.dequeue()
      if !seenFlows.contains(flow.name) then
        seenFlows += (flow.name -> flow)
        OrderedFlow
          .getCalleeNames(flow)
          .flatMap(allFlowDefs.get)
          .filterNot(next => seenFlows.contains(next.name))
          .foreach(queue.enqueue)

    val reachableCallees =
      seenFlows.values.flatMap(OrderedFlow.getCalleeNames).toSet

    val reachableBlocks = expandStaticAssetReferences(
      seeds = reachableCallees.flatMap(blockDefs.get),
      blockDefs = blockDefs
    )

    ProgramTrace(
      blocks = reachableBlocks.map(block => block.name -> block).toMap,
      builtins = reachableCallees.flatMap(name => builtinDefs.get(name).map(name -> _)).toMap,
      flows = seenFlows.toMap
    )

  /** Expands the seed set of block defs (those directly called from a reachable flow) with the transitive closure of
    * `${name()}` references appearing inside `StaticAsset` bodies. Asset blocks that are only referenced via inline
    * interpolation — and never directly called from a flow — would otherwise be pruned as unreachable and disappear
    * from `blockDefs` before the linker runs, causing `AssetInliner` to fail with an "unknown block" diagnostic.
    *
    * Only `StaticAsset` bodies are scanned (LLM `Asset` content is opaque and not re-scanned at link time, matching
    * the inliner's own contract). Cycles among static assets are tolerated here — the inliner will surface them with
    * a clear error later.
    */
  private def expandStaticAssetReferences(
      seeds: Iterable[BlockDef],
      blockDefs: Map[String, BlockDef]
  ): List[BlockDef] =
    val resolved = mutable.LinkedHashMap.empty[String, BlockDef]
    val queue = mutable.Queue.from(seeds)
    while queue.nonEmpty do
      val block = queue.dequeue()
      if !resolved.contains(block.name) then
        resolved += (block.name -> block)
        block.kind match
          case BlockKind.StaticAsset(_, _, content) =>
            AssetReferences
              .extract(content)
              .flatMap(blockDefs.get)
              .filterNot(next => resolved.contains(next.name))
              .foreach(queue.enqueue)
          case _ => ()
    resolved.values.toList
