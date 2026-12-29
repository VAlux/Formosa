package lang

import lang.model.flow.OrderedFlow
import lang.model.{AssetReferences, StaticAssetDef, BuiltinDef}

import scala.collection.mutable

final case class ProgramTrace(
    staticAssets: Map[String, StaticAssetDef],
    builtins: Map[String, BuiltinDef],
    flows: Map[String, OrderedFlow]
)

object ProgramTrace:

  /** Returns the transitive set of assets, builtins, and non-Main flows reachable from Main. */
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

    val assetDefs = program.staticAssets.map(asset => asset.name -> asset).toMap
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

    val included = program.generatedCallables.filter(g => reachableCallees(g.name)).flatMap(AssetReferences.extract)
    val reachableAssets = expandStaticAssetReferences(
      seeds = (reachableCallees ++ included).flatMap(assetDefs.get),
      assetDefs = assetDefs
    )

    ProgramTrace(
      staticAssets = reachableAssets.map(asset => asset.name -> asset).toMap,
      builtins = reachableCallees.flatMap(name => builtinDefs.get(name).map(name -> _)).toMap,
      flows = seenFlows.toMap
    )

  /** Include transitive inline asset references. The inliner checks for cycles. */
  private def expandStaticAssetReferences(
      seeds: Iterable[StaticAssetDef],
      assetDefs: Map[String, StaticAssetDef]
  ): List[StaticAssetDef] =
    val resolved = mutable.LinkedHashMap.empty[String, StaticAssetDef]
    val queue = mutable.Queue.from(seeds)
    while queue.nonEmpty do
      val asset = queue.dequeue()
      if !resolved.contains(asset.name) then
        resolved += (asset.name -> asset)
        AssetReferences
          .extract(asset.body.content)
          .flatMap(assetDefs.get)
          .filterNot(next => resolved.contains(next.name))
          .foreach(queue.enqueue)
    resolved.values.toList
