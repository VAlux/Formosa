package lang.compiler

import lang.assembler.WasmAssembler
import lang.runtime.GraalWasmRunner
import lang.{BlockDef, BlockState}

import scala.concurrent.{ExecutionContext, Future}

object Crystalliser:

  def crystallise(block: BlockDef, compiler: Compiler, asm: WasmAssembler)(using ExecutionContext): Future[BlockDef] =
    for
      wat <- compiler.generateWAT(block)
      bytes <- Future(asm.watToWasm(wat))
      examplesPassed = runExamples(block, bytes)
    yield
      if examplesPassed then {
        println(s"✓ All examples passed for block: ${block.name}")
        block.copy(state = BlockState.Crystallized, wat = Some(wat), wasmBytes = Some(bytes))
      } else sys.error(s"Tests failed for block: ${block.name}")

  private def runExamples(block: BlockDef, bytes: Array[Byte]): Boolean =
    block.examples.forall { ex =>
      val args = block.inputs
        .zip(ex.args.value)
        .map { case (port, arg) => GraalWasmRunner.jsonToJvmArg(port.tpe, arg) }

      val out = GraalWasmRunner.callRun(bytes, args*)
      val result = GraalWasmRunner.jvmToJson(block.output.tpe, out)

      println(s"Checking example for block: ${block.name} :: ${ex.args} => ${ex.value}, got: $result")
      // very naive equality; refine (tolerances for floats, object/array deep equals, etc.)
      result == ex.value
    }
