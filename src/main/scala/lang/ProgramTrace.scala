package lang

import lang.model.flow.OrderedFlow
import lang.model.{BlockDef, BuiltinDef}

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
              "No MAIN flow found — add a '### Flow: Main(...)' section"
            )
          )
        )
      case Some(mainFlow) =>
        val allFlowDefs = program.orderedFlows
          .filterNot(_.name.equalsIgnoreCase("Main"))
          .map(flow => flow.name -> flow)
          .toMap

        val blockDefs = program.blocks.map(block => block.name -> block).toMap
        val builtinDefs = program.builtins.map(builtin => builtin.name -> builtin).toMap

        val seenFlows = mutable.LinkedHashMap.empty[String, OrderedFlow]
        val queue = mutable.Queue.from(OrderedFlow.getCalleeNames(mainFlow).flatMap(allFlowDefs.get))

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
          OrderedFlow.getCalleeNames(mainFlow) ++ seenFlows.values.flatMap(OrderedFlow.getCalleeNames)

        Right(
          ProgramTrace(
            blocks = reachableCallees.flatMap(name => blockDefs.get(name).map(name -> _)).toMap,
            builtins = reachableCallees.flatMap(name => builtinDefs.get(name).map(name -> _)).toMap,
            flows = seenFlows.toMap
          )
        )
