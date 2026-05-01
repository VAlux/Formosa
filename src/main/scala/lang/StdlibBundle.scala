package lang

import lang.model.flow.Flow.StructDef
import lang.model.{Block, BlockDef, BlockState}
import logging.Logger
import shared.Resources
import versioning.cas.BlockDigests

import java.nio.file.Paths
import scala.jdk.CollectionConverters.*
import scala.util.Try

object StdlibBundle:
  val CurrentAbiVersion = 2
  private val stdlibRoot = "stdlib"
  private val bundledManifestResource = s"$stdlibRoot/bundled/manifest.json"

  private lazy val bundledBlocks: Map[String, BundledBlockEntry] =
    val manifestText = Resources.load(bundledManifestResource).getOrElse("""{"abiVersion":2,"blocks":[]}""")
    val manifestJson = ujson.read(manifestText)
    val abiVersion = manifestJson.obj.get("abiVersion").map(_.num.toInt).getOrElse(0)
    if abiVersion != CurrentAbiVersion then
      throw RuntimeException(
        s"Bundled stdlib artifact ABI version $abiVersion does not match runtime version $CurrentAbiVersion"
      )

    manifestJson("blocks").arr.map { block =>
      val entry = BundledBlockEntry(
        name = block("name").str,
        signature = block.obj.get("signature").map(_.str),
        module = block.obj.get("module").map(_.str),
        goResource = block("goResource").str
      )
      entry.name -> entry
    }.toMap

  def resolveImport(currentStdPath: String, rawImport: String): String =
    if isStdImport(rawImport) then normalizeStdImport(rawImport)
    else
      val base = Option(Paths.get(currentStdPath).getParent).getOrElse(Paths.get(""))
      normalizeStdRelativePath(base.resolve(rawImport).normalize().toString)

  def isStdImport(path: String): Boolean =
    path.trim.startsWith("std/")

  def normalizeStdImport(path: String): String =
    val withoutPrefix = path.trim.stripPrefix("std/")
    normalizeStdRelativePath(withoutPrefix)

  private def normalizeStdRelativePath(raw: String): String =
    val normalized = raw.replace('\\', '/')

    val path = Paths.get(normalized).normalize()
    if path.isAbsolute then throw RuntimeException(s"Stdlib import must be relative, got '$raw'")

    val rendered = path.iterator().asScala.map(_.toString).mkString("/")
    if rendered.isEmpty || rendered == "." || rendered.startsWith("..")
    then throw RuntimeException(s"Stdlib import escapes the stdlib root: '$raw'")

    rendered

  def loadSource(stdPath: String): String =
    val normalized = normalizeStdRelativePath(stdPath)
    Resources
      .load(s"$stdlibRoot/$normalized")
      .getOrElse(throw RuntimeException(s"Missing bundled stdlib module: std/$normalized"))

  def tryLoadBlock(blockDef: BlockDef, structs: List[StructDef] = Nil): Option[Block] =
    bundledBlocks.get(blockDef.name).flatMap { entry =>
      val moduleStructs = entry.module.flatMap(moduleStructDefs).getOrElse(structs)
      val runtimeSignature = BlockDigests.signaturePayload(blockDef, moduleStructs)
      val bundledSignature = entry.module.flatMap(moduleSignature(_, blockDef.name)).orElse(entry.signature)

      if !bundledSignature.contains(runtimeSignature) then None
      else
        Resources.load(entry.goResource).map { goSource =>
          Logger.info("stdlib", s"using bundled stdlib artifact for '${blockDef.name}'")
          Block(blockDef.copy(state = BlockState.Crystallized), goSource)
        }
    }

  private def moduleSignature(modulePath: String, blockName: String): Option[String] =
    Try(ImportResolver.load(ImportSource.fromStdlib(modulePath))).toOption.flatMap { program =>
      program.toOption.flatMap { loaded =>
        loaded.blocks
          .find(_.name == blockName)
          .map(blockDef => BlockDigests.signaturePayload(blockDef, loaded.structs))
      }
    }

  private def moduleStructDefs(modulePath: String): Option[List[StructDef]] =
    Try(ImportResolver.load(ImportSource.fromStdlib(modulePath))).toOption.flatMap(_.toOption.map(_.structs))

  private case class BundledBlockEntry(
      name: String,
      signature: Option[String],
      module: Option[String],
      goResource: String
  )
