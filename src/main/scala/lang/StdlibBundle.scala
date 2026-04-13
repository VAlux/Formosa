package lang

import logging.Logger
import versioning.cas.BlockDigests

import java.nio.file.Paths
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}

object StdlibBundle:
  private val stdlibRoot = "stdlib"
  private val cacheManifestResource = s"$stdlibRoot/cache/manifest.json"
  val CurrentAbiVersion = 1

  private case class BundledBlockEntry(
      name: String,
      signature: Option[String],
      module: Option[String],
      cResource: String
  )

  private lazy val bundledBlocks: Map[String, BundledBlockEntry] =
    val manifestText = resourceText(cacheManifestResource).getOrElse("""{"abiVersion":1,"blocks":[]}""")
    val manifestJson = ujson.read(manifestText)
    val abiVersion = manifestJson.obj.get("abiVersion").map(_.num.toInt).getOrElse(0)
    if abiVersion != CurrentAbiVersion then
      throw RuntimeException(
        s"Bundled stdlib cache ABI version $abiVersion does not match runtime version $CurrentAbiVersion"
      )
    manifestJson("blocks").arr.map { block =>
      val entry = BundledBlockEntry(
        name = block("name").str,
        signature = block.obj.get("signature").map(_.str),
        module = block.obj.get("module").map(_.str),
        cResource = block("cResource").str
      )
      entry.name -> entry
    }.toMap

  def isStdImport(path: String): Boolean =
    path.trim.startsWith("std/")

  def normalizeStdImport(path: String): String =
    val withoutPrefix = path.trim.stripPrefix("std/")
    normalizeStdRelativePath(withoutPrefix)

  def resolveImport(currentStdPath: String, rawImport: String): String =
    if isStdImport(rawImport) then normalizeStdImport(rawImport)
    else
      val base = Option(Paths.get(currentStdPath).getParent).getOrElse(Paths.get(""))
      normalizeStdRelativePath(base.resolve(rawImport).normalize().toString)

  def loadSource(stdPath: String): String =
    val normalized = normalizeStdRelativePath(stdPath)
    resourceText(s"$stdlibRoot/$normalized")
      .getOrElse(throw RuntimeException(s"Missing bundled stdlib module: std/$normalized"))

  def tryLoadBlock(blockDef: BlockDef, structs: List[StructDef] = Nil): Option[Block] =
    bundledBlocks.get(blockDef.name).flatMap { entry =>
      val runtimeSignature = BlockDigests.signaturePayload(blockDef, structs)
      val bundledSignature = entry.signature.orElse(entry.module.flatMap(moduleSignature(_, blockDef.name)))
      if !bundledSignature.contains(runtimeSignature) then None
      else
        resourceText(entry.cResource).map { cSource =>
          Logger.info("stdlib", s"using bundled stdlib artifact for '${blockDef.name}'")
          Block(blockDef.copy(state = BlockState.Crystallized), cSource)
        }
    }

  private def resourceText(resourcePath: String): Option[String] =
    Option(getClass.getClassLoader.getResourceAsStream(resourcePath)).map { input =>
      Using.resource(input)(in => new String(in.readAllBytes(), "UTF-8"))
    }

  private def moduleSignature(modulePath: String, blockName: String): Option[String] =
    Try(ImportResolver.load(ImportSource.fromStdlib(modulePath))).toOption
      .flatMap(_.blocks.find(_.name == blockName))
      .map(blockDef => BlockDigests.signaturePayload(blockDef))

  private def normalizeStdRelativePath(raw: String): String =
    val normalized = raw.replace('\\', '/')

    val path = Paths.get(normalized).normalize()
    if path.isAbsolute then throw RuntimeException(s"Stdlib import must be relative, got '$raw'")

    val rendered = path.iterator().asScala.map(_.toString).mkString("/")
    if rendered.isEmpty || rendered == "." || rendered.startsWith("..")
    then throw RuntimeException(s"Stdlib import escapes the stdlib root: '$raw'")

    rendered
