package backend.go

import _root_.lang.ImportResolver
import _root_.lang.backend.{BackendStdlib, BlockCompiler}
import _root_.lang.compiler.Crystalliser
import _root_.lang.model.Block
import _root_.lang.parser.Parser
import lang.model.flow.Flow
import logging.Logger
import versioning.cas.BlockStorage

import java.nio.file.{Files, Path, StandardOpenOption}
import scala.concurrent.duration.*
import scala.concurrent.{Await, ExecutionContext}
import scala.jdk.CollectionConverters.*

object GoStdlib extends BackendStdlib:
  override def tryLoadBlock(blockDef: _root_.lang.model.BlockDef, structs: List[Flow.StructDef] = Nil): Option[Block] =
    GoStdlibBundle.tryLoadBlock(blockDef, structs)

  override def bundle(
      sourceDir: Path,
      bundledDir: Path,
      blockStorage: BlockStorage,
      compiler: BlockCompiler,
      buildDir: Option[Path],
      timeoutSeconds: Int
  )(using ExecutionContext): Unit =
    new GoStdlibBundler(blockStorage, compiler, buildDir, timeoutSeconds).bundle(sourceDir, bundledDir)

final class GoStdlibBundler(
    blockStorage: BlockStorage,
    compiler: BlockCompiler,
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
            val nextSignature = GoBackend.blockSignaturePayload(blockDef, program.structs)
            if existingSignature != nextSignature then
              sys.error(s"Conflicting stdlib block definitions detected for '${blockDef.name}' while bundling")
            inner
          case None =>
            val signature = GoBackend.blockSignaturePayload(blockDef, program.structs)
            val block = blockStorage
              .tryLoad(blockDef, program.structs)
              .orElse(GoStdlibBundle.tryLoadBlock(blockDef, program.structs))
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
    val manifestBlocks = blocks.values.toList.sortBy(_._3.definition.name).map { case (modulePath, signature, block) =>
      val resource = s"formosa-backends/go/stdlib/bundled/blocks/${block.definition.name}.go"
      Files.writeString(bundledDir.resolve("blocks").resolve(s"${block.definition.name}.go"), block.source)
      ujson.Obj(
        "name" -> block.definition.name,
        "module" -> modulePath,
        "signature" -> signature,
        "resource" -> resource
      )
    }

    val manifest = ujson.Obj(
      "backendId" -> "go",
      "abiVersion" -> GoStdlibBundle.CurrentAbiVersion,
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
