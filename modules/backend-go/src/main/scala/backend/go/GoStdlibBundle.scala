package backend.go

import _root_.lang.{ImportResolver, ImportSource}
import _root_.lang.backend.GeneratedArtifact
import _root_.lang.model.flow.Flow.StructDef
import _root_.lang.model.{Block, BlockDef, BlockState}
import shared.Resources

import versioning.cas.BlockDigests

object GoStdlibBundle:
  val CurrentAbiVersion = 3
  private val backendId = GeneratedArtifact.GoBackendId
  private val bundledRoot = "formosa-backends/go/stdlib/bundled"
  private val bundledManifestResource = s"$bundledRoot/manifest.json"

  private lazy val bundledBlocks: Map[String, BundledBlockEntry] =
    val manifestText =
      Resources.load(bundledManifestResource).getOrElse(sys.error("Missing Go stdlib manifest"))
    val manifestJson = ujson.read(manifestText)
    val manifestBackend = manifestJson("backendId").str
    val abiVersion = manifestJson("abiVersion").num.toInt
    if manifestBackend != backendId.value then
      throw RuntimeException(s"Bundled stdlib backend '$manifestBackend' does not match '${backendId.value}'")
    if abiVersion != CurrentAbiVersion then
      throw RuntimeException(
        s"Bundled Go stdlib artifact ABI version $abiVersion does not match runtime version $CurrentAbiVersion"
      )

    val entries = manifestJson("blocks").arr.toList
    val modules = entries.map(_("module").str).distinct.map { path =>
      val program = ImportResolver.load(ImportSource.fromStdlib(path))
        .fold(errors => sys.error(errors.diagnostics.map(_.message).mkString("\n")), identity)
      path -> program
    }.toMap
    entries.map { entry =>
      val name = entry("name").str
      val program = modules(entry("module").str)
      val block = program.blocks.find(_.name == name).getOrElse(sys.error(s"Missing bundled declaration '$name'"))
      name -> BundledBlockEntry(BlockDigests.defDigest(block, program.structs, GoBackend), entry("resource").str)
    }.toMap

  def tryLoadBlock(blockDef: BlockDef, structs: List[StructDef] = Nil): Option[Block] =
    for
      entry <- bundledBlocks.get(blockDef.name)
      if entry.digest == BlockDigests.defDigest(blockDef, structs, GoBackend)
      source <- Resources.load(entry.resource)
    yield Block(
      blockDef.copy(state = BlockState.Crystallized),
      GeneratedArtifact.single(backendId, s"${FormosaGoTypeMapping.sanitizeName(blockDef.name)}.go", source)
    )

  private case class BundledBlockEntry(digest: String, resource: String)
