package lang.compiler

import lang.model.{AssetPaths, StaticAssetContent}

import java.nio.file.Files

/** Resolve all references before writing any static asset beside the executable. */
object AssetWriter:
  def writeAssets(context: LinkerContext): Unit =
    val contents = context.assets.view.mapValues(_.body.content).toMap
    AssetInliner.expand(contents).foreach { (name, content) =>
      val StaticAssetContent(contentType, directory, _) = context.assets(name).body
      val path = context.outputDir.resolve(AssetPaths.relativePath(name, contentType, directory))
      Files.createDirectories(path.getParent)
      Files.writeString(path, content)
    }
