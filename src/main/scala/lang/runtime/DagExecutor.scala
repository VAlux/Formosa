package lang.runtime

import lang.*
import ujson.Value
import versioning.cas.BlockStorage
import versioning.excache.BlockExecutionCache

import scala.collection.mutable

final class DagExecutor(cas: BlockStorage, exCache: BlockExecutionCache):
  /** Execute a flow with given flow-level inputs; returns flow-level outputs. */
  def runFlow(program: ProgramDef, flow: Flow, flowInputs: Map[String, ujson.Value]): Map[String, ujson.Value] =
    // 1) Validate presence of blocks and types
    val blocksByName = program.blocks.map(b => b.name -> b).toMap
    validateFlow(program, flow, blocksByName)

    // 2) Build dependency map: for each block input port, find its provider endpoint
    val inWires = flow.wires.collect { case Wire(Endpoint.In(wireInputPort), Endpoint.Block(block, port)) =>
      (block, port) -> wireInputPort
    }.toMap

    val edgeWires = flow.wires.collect {
      case Wire(Endpoint.Block(leftBlock, outputPort), Endpoint.Block(rightBlock, inputPort)) =>
        (rightBlock, inputPort) -> (leftBlock, outputPort)
    }.toMap

    val outWires = flow.wires.collect { case Wire(Endpoint.Block(block, outputPort), Endpoint.Out(wireOutputPort)) =>
      wireOutputPort -> (block, outputPort)
    }.toMap

    val readyValues = mutable.Map[String, ujson.Value]() // keys: "Block.port" and "OUT.port"

    // seed "IN.*"
    flow.inputs.foreach { flowInputPort =>
      val flowInputValue = flowInputs.getOrElse(
        flowInputPort.name,
        throw new NoSuchElementException(s"Missing flow input port ${flowInputPort.name}")
      )

      readyValues += s"IN.${flowInputPort.name}" -> flowInputValue
    }

    // 3) topological execution: run blocks whose all inputs are available
    val executed = mutable.Set[String]()
    val allBlockNames = Flow.getBlockNames(flow)

    // Preload pinned refs for blocks
    val pinnedRef: Map[String, String] = allBlockNames.map { blockName =>
      blockName -> cas.pinned(blockName).getOrElse(sys.error(s"No pinned version for block '$blockName'"))
    }.toMap

    // Execute until all reachable blocks done or no progress
    var progressed = true
    while (progressed) {
      progressed = false
      for blockName <- allBlockNames if !executed(blockName) do
        val blockDefinition = blocksByName(blockName)
        // gather input arguments for this block
        val args: Seq[Any] =
          blockDefinition.inputs.flatMap { inputPort =>
            // source can be IN.pin or another block's output
            inWires
              .get(blockName -> inputPort.name)
              .flatMap(inputPortName => readyValues.get(s"IN.$inputPortName"))
              .orElse {
                edgeWires
                  .get(blockName -> inputPort.name)
                  .flatMap { case (sourceBlockName, sourceOutPort) =>
                    readyValues.get(s"$sourceBlockName.$sourceOutPort")
                  }
              }
              .map(v => GraalWasmRunner.jsonToValue(inputPort.tpe, v))
          }

        // 4) memoized block call
        val ref = pinnedRef(blockName)
        val argsBytes = args.flatMap(_.toString.getBytes("UTF-8")).toArray

        exCache
          .get(ref, argsBytes)
          .orElse {
            cas
              .loadWasm(ref)
              .map(wasm => GraalWasmRunner.run(wasm, args.toArray*))
              .map(out => GraalWasmRunner.valueToJson(blockDefinition.output.tpe, out))
          }
          .foreach((result: Value) => {
            readyValues += s"$blockName.${blockDefinition.output.name}" -> result
            exCache.put(ref, argsBytes, result)
          })

        executed += blockName
        progressed = true
    }

    // 6) collect OUT.*
    val outMap = flow.outputs.map { pout =>
      val src = outWires.getOrElse(pout.name, sys.error(s"Flow OUT.${pout.name} not wired"))
      val v = readyValues.getOrElse(
        s"${src._1}.${src._2}",
        throw new NoSuchElementException(s"Value for ${src._1}.${src._2} not available")
      )
      pout.name -> v
    }.toMap

    outMap

  // --- simple structural/type validation ---
  private def validateFlow(program: ProgramDef, f: Flow, blocks: Map[String, BlockDef]): Unit =
    // 1) blocks exist
    f.wires.foreach {
      case Wire(Endpoint.Block(b, _), _) if !blocks.contains(b) =>
        sys.error(s"Flow ${f.name}: unknown block '$b'")
      case Wire(_, Endpoint.Block(b, _)) if !blocks.contains(b) =>
        sys.error(s"Flow ${f.name}: unknown block '$b'")
      case _ => ()
    }
    // 2) ports exist & types match for connected edges
    def portTypeOf(ep: Endpoint): String = ep match
      case Endpoint.In(p) =>
        f.inputs
          .find(_.name == p)
          .map(_.tpe)
          .getOrElse(sys.error(s"Flow ${f.name}: unknown IN.$p"))
      case Endpoint.Out(p) =>
        f.outputs
          .find(_.name == p)
          .map(_.tpe)
          .getOrElse(sys.error(s"Flow ${f.name}: unknown OUT.$p"))
      case Endpoint.Block(b, p) =>
        // could be input or output; resolve from context where used
        // We’ll resolve in edge checks below.
        "?"

    // For each wire, find source/target concrete port types
    f.wires.foreach {
      case Wire(Endpoint.In(pin), Endpoint.Block(b, in)) =>
        val tSrc = f.inputs.find(_.name == pin).map(_.tpe).get
        val tDst = blocks(b).inputs
          .find(_.name == in)
          .map(_.tpe)
          .getOrElse(sys.error(s"$b has no input '$in'"))
        if tSrc != tDst then sys.error(s"Type mismatch: IN.$pin:$tSrc -> $b.$in:$tDst")

      case Wire(Endpoint.Block(b1, out), Endpoint.Block(b2, in)) =>
        val tSrc = blocks(b1).output.tpe
        val tDst = blocks(b2).inputs
          .find(_.name == in)
          .map(_.tpe)
          .getOrElse(sys.error(s"$b2 has no input '$in'"))

        if tSrc != tDst then sys.error(s"Type mismatch: $b1.$out:$tSrc -> $b2.$in:$tDst")

      case Wire(Endpoint.Block(b, out), Endpoint.Out(pout)) =>
        val tSrc = blocks(b).output.tpe
        val tDst = f.outputs
          .find(_.name == pout)
          .map(_.tpe)
          .getOrElse(sys.error(s"Flow ${f.name} unknown OUT.$pout"))

        if tSrc != tDst then sys.error(s"Type mismatch: $b.$out:$tSrc -> OUT.$pout:$tDst")

      case other =>
        sys.error(s"Unsupported wire: $other")
    }
