package lang.assembler

trait WasmAssembler:
  def watToWasm(wat: String): Array[Byte]

