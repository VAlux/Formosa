package lang.assembler

import tools.BundledTools

import java.nio.file.{Files, StandardOpenOption}
import scala.sys.process.*

final class Wat2WasmBundledAssembler extends WasmAssembler:

  def watToWasm(wat: String): Array[Byte] =
    val platform = BundledTools.detectPlatform()
    val resource = s"wabt/${platform.folder}/bin/wat2wasm${platform.exeSuffix}"

    val wat2wasmTool = BundledTools.materializeTool(resource, s"wat2wasm${platform.exeSuffix}")

    val tmpDir = Files.createTempDirectory("formosa_wabt_")
    val watFile = tmpDir.resolve("block.wat")
    val wasmFile = tmpDir.resolve("block.wasm")
    Files.writeString(watFile, wat, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)

    val cmd = Seq(wat2wasmTool.toString, watFile.toString, "-o", wasmFile.toString)
    val exitCode = Process(cmd).!(ProcessLogger(System.out.append, System.err.append))

    try
      if exitCode != 0
      then throw new RuntimeException(s"wat2wasm failed ($exitCode): ${System.err.toString}\nWAT:\n$wat")
      else Files.readAllBytes(wasmFile)
    finally
      try
        Files.deleteIfExists(watFile)
        Files.deleteIfExists(wasmFile)
        Files.deleteIfExists(tmpDir)
      catch
        case _ =>
          // Ignore cleanup errors, we tried our best
          System.err.println(s"Failed to clean up temporary files: $watFile, $wasmFile, $tmpDir")
