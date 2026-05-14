package lang.compiler

import lang.backend.GeneratedArtifact
import lang.model.{BlockDef, BlockKind}

import java.nio.file.{Files, Path}

/** Backend-agnostic writer for the content of asset blocks.
  *
  * For each asset block in the [[LinkerContext]], writes the crystallized artifact (raw asset bytes) to its declared
  * relative path under the linker's output directory. Backends still own the generation of their loader function
  * (see [[lang.backend.LanguageBackend.assetLoaderArtifact]]) — only the content file placement is shared.
  *
  * Before writing, [[AssetInliner]] resolves `${name()}` references inside `StaticAsset` content so the file on disk
  * is fully baked.
  */
object AssetWriter:
  /** Returns the names of asset blocks whose content was written. */
  def writeAssets(context: LinkerContext): List[String] =
    val resolved = AssetInliner.expand(context.blockDefs, context.blockArtifacts)
    resolved.iterator.collect {
      case (name, artifact) if isAsset(context.blockDefs.get(name)) =>
        writeArtifact(context.outputDir, artifact)
        name
    }.toList

  def isAsset(blockDef: Option[BlockDef]): Boolean =
    blockDef.exists(block => BlockKind.assetTarget(block.kind).isDefined)

  private def writeArtifact(outputDir: Path, artifact: GeneratedArtifact): Unit =
    artifact.files.foreach { file =>
      val path = outputDir.resolve(file.path)
      Option(path.getParent).foreach(Files.createDirectories(_))
      Files.writeString(path, file.content)
    }
