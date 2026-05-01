package backend.go

import _root_.lang.{ImportResolver, ImportSource}
import _root_.lang.backend.GeneratedArtifact
import _root_.lang.model.flow.Flow.StructDef
import _root_.lang.model.{Block, BlockDef, BlockState}
import logging.Logger
import shared.Resources

import scala.util.Try

object GoStdlibBundle:
  val CurrentAbiVersion = 3
  private val backendId = GeneratedArtifact.GoBackendId
  private val bundledRoot = "formosa-backends/go/stdlib/bundled"
  private val bundledManifestResource = s"$bundledRoot/manifest.json"

  private lazy val bundledBlocks: Map[String, BundledBlockEntry] =
    val manifestText =
      Resources.load(bundledManifestResource).getOrElse("""{"backendId":"go","abiVersion":3,"blocks":[]}""")
    val manifestJson = ujson.read(manifestText)
    val manifestBackend = manifestJson.obj.get("backendId").map(_.str).getOrElse("go")
    val abiVersion = manifestJson.obj.get("abiVersion").map(_.num.toInt).getOrElse(0)
    if manifestBackend != backendId.value then
      throw RuntimeException(s"Bundled stdlib backend '$manifestBackend' does not match '${backendId.value}'")
    if abiVersion != CurrentAbiVersion then
      throw RuntimeException(
        s"Bundled Go stdlib artifact ABI version $abiVersion does not match runtime version $CurrentAbiVersion"
      )

    manifestJson("blocks").arr.map { block =>
      val entry = BundledBlockEntry(
        name = block("name").str,
        signature = block.obj.get("signature").map(_.str),
        module = block.obj.get("module").map(_.str),
        resource = block("resource").str
      )
      entry.name -> entry
    }.toMap

  def tryLoadBlock(blockDef: BlockDef, structs: List[StructDef] = Nil): Option[Block] =
    bundledBlocks.get(blockDef.name).flatMap { entry =>
      val moduleStructs = entry.module.flatMap(moduleStructDefs).getOrElse(structs)
      val runtimeSignature = GoBackend.blockSignaturePayload(blockDef, moduleStructs)
      val bundledSignature = entry.module.flatMap(moduleSignature(_, blockDef.name)).orElse(entry.signature)

      if !bundledSignature.contains(runtimeSignature) then None
      else
        Resources.load(entry.resource).map { source =>
          Logger.info("stdlib", s"using bundled Go stdlib artifact for '${blockDef.name}'")
          Block(
            blockDef.copy(state = BlockState.Crystallized),
            GeneratedArtifact.single(backendId, s"${FormosaGoTypeMapping.sanitizeName(blockDef.name)}.go", source)
          )
        }
    }

  private def moduleSignature(modulePath: String, blockName: String): Option[String] =
    Try(ImportResolver.load(ImportSource.fromStdlib(modulePath))).toOption.flatMap { program =>
      program.toOption.flatMap { loaded =>
        loaded.blocks
          .find(_.name == blockName)
          .map(blockDef => GoBackend.blockSignaturePayload(blockDef, loaded.structs))
      }
    }

  private def moduleStructDefs(modulePath: String): Option[List[StructDef]] =
    Try(ImportResolver.load(ImportSource.fromStdlib(modulePath))).toOption.flatMap(_.toOption.map(_.structs))

  private case class BundledBlockEntry(
      name: String,
      signature: Option[String],
      module: Option[String],
      resource: String
  )
