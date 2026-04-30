package lang

import lang.compiler.{Compiler, Crystalliser}
import lang.model.Block
import lang.parser.Parser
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

  def bundle(sourceDir: Path, bundledDir: Path)(using ExecutionContext): Unit =
    val modules = Files
      .walk(sourceDir)
      .iterator()
      .asScala
      .filter(path => Files.isRegularFile(path) && path.toString.endsWith(".md"))
      .toList
      .sorted

    val blocks = modules.foldLeft(Map.empty[String, (String, String, Block)]) { (acc, module) =>
      val modulePath = normalizeModulePath(sourceDir.relativize(module))
      val (_, localRaw) = Parser.parseRaw(Files.readString(module), module.toString).fold(
        report => sys.error(report.diagnostics.map(_.message).mkString("\n")),
        identity
      )
      val program = ImportResolver.load(module).fold(
        report => sys.error(report.diagnostics.map(_.message).mkString("\n")),
        identity
      )
      val blocksByName = program.blocks.map(block => block.name -> block).toMap

      localRaw.blocks.foldLeft(acc) { (inner, localBlock) =>
        val blockDef =
          blocksByName.getOrElse(localBlock.name, sys.error(s"Missing resolved stdlib block '${localBlock.name}'"))
        inner.get(blockDef.name) match
          case Some((_, existingSignature, existing)) =>
            val nextSignature = BlockDigests.signaturePayload(blockDef, program.structs)
            if existingSignature != nextSignature then
              sys.error(s"Conflicting stdlib block definitions detected for '${blockDef.name}' while bundling")
            inner
          case None =>
            val signature = BlockDigests.signaturePayload(blockDef, program.structs)
            val block = blockStorage
              .tryLoad(blockDef, program.structs)
              .orElse(StdlibBundle.tryLoadBlock(blockDef, program.structs))
              .getOrElse {
                Logger.info("stdlib", s"crystallizing stdlib block '${blockDef.name}'")
                Await.result(
                  Crystalliser
                    .crystallise(blockDef, compiler, buildDir, program.structs)
                    .map {
                      case Left(report) => sys.error(report.diagnostics.map(_.message).mkString("\n"))
                      case Right(block) => blockStorage.storeBlock(block, program.structs).block
                    },
                  timeoutSeconds.seconds
                )
              }
            inner + (blockDef.name -> (modulePath, signature, block))
      }
    }

    Files.createDirectories(bundledDir.resolve("blocks"))
    val manifestBlocks = blocks.values.toList.sortBy(_._3.definition.name).map { case (modulePath, _, block) =>
      val goResource = s"stdlib/bundled/blocks/${block.definition.name}.go"
      Files.writeString(bundledDir.resolve("blocks").resolve(s"${block.definition.name}.go"), block.goSource)
      ujson.Obj(
        "name" -> block.definition.name,
        "module" -> modulePath,
        "goResource" -> goResource
      )
    }

    val manifest = ujson.Obj(
      "abiVersion" -> StdlibBundle.CurrentAbiVersion,
      "blocks" -> ujson.Arr.from(manifestBlocks)
    )
    Files.writeString(
      bundledDir.resolve("manifest.json"),
      ujson.write(manifest, indent = 2) + "\n",
      StandardOpenOption.CREATE,
      StandardOpenOption.TRUNCATE_EXISTING
    )

  private def normalizeModulePath(path: Path): String =
    path.iterator().asScala.map(_.toString).mkString("/")
