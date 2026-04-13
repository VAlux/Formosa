package lang

import lang.compiler.{Compiler, Crystalliser}
import logging.Logger
import versioning.cas.{BlockDigests, BlockStorage}

import java.nio.file.{Files, Path, StandardOpenOption}
import scala.concurrent.duration.*
import scala.concurrent.{Await, ExecutionContext}
import scala.jdk.CollectionConverters.*

final class StdlibBundler(
    blockStorage: BlockStorage,
    compiler: Compiler,
    buildDir: Option[Path],
    timeoutSeconds: Int
):

  def bundle(sourceDir: Path, cacheDir: Path)(using ExecutionContext): Unit =
    val modules = Files
      .walk(sourceDir)
      .iterator()
      .asScala
      .filter(path => Files.isRegularFile(path) && path.toString.endsWith(".md"))
      .toList
      .sorted

    val blocks = modules.foldLeft(Map.empty[String, Block]) { (acc, module) =>
      val program = ImportResolver.load(module)
      program.blocks.foldLeft(acc) { (inner, blockDef) =>
        inner.get(blockDef.name) match
          case Some(existing) =>
            val existingSignature = BlockDigests.signaturePayload(existing.definition, program.structs)
            val nextSignature = BlockDigests.signaturePayload(blockDef, program.structs)
            if existingSignature != nextSignature then
              sys.error(s"Conflicting stdlib block definitions detected for '${blockDef.name}' while bundling")
            inner
          case None =>
            val block = blockStorage
              .tryLoad(blockDef, program.structs)
              .orElse(StdlibBundle.tryLoadBlock(blockDef, program.structs))
              .getOrElse {
                Logger.info("stdlib", s"crystallizing stdlib block '${blockDef.name}'")
                Await.result(
                  Crystalliser
                    .crystallise(blockDef, compiler, buildDir, program.structs)
                    .map(b => blockStorage.storeBlock(b, program.structs).block),
                  timeoutSeconds.seconds
                )
              }
            inner + (blockDef.name -> block)
      }
    }

    Files.createDirectories(cacheDir.resolve("blocks"))
    val manifestBlocks = blocks.values.toList.sortBy(_.definition.name).map { block =>
      val cResource = s"stdlib/cache/blocks/${block.definition.name}.c"
      Files.writeString(cacheDir.resolve("blocks").resolve(s"${block.definition.name}.c"), block.cSource)
      ujson.Obj(
        "name" -> block.definition.name,
        "signature" -> BlockDigests.signaturePayload(block.definition),
        "cResource" -> cResource
      )
    }

    val manifest = ujson.Obj(
      "abiVersion" -> StdlibBundle.CurrentAbiVersion,
      "blocks" -> ujson.Arr.from(manifestBlocks)
    )
    Files.writeString(
      cacheDir.resolve("manifest.json"),
      ujson.write(manifest, indent = 2) + "\n",
      StandardOpenOption.CREATE,
      StandardOpenOption.TRUNCATE_EXISTING
    )
