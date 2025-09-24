package versioning.excache

import tools.BundledTools

import java.nio.file.{Files, Path, StandardOpenOption}

final class BlockExecutionCache(root: Path):
  private val base = root.resolve("excache")
  Files.createDirectories(base)

  /** Lookup cached result for (blockVersionDigest, argsJsonBytes). */
  def get(blockDigest: String, argsBytes: Array[Byte]): Option[ujson.Value] =
    val (dir, file) = pathOf(blockDigest, argsBytes)
    val p = dir.resolve(file)
    if Files.exists(p) then Some(ujson.read(Files.readString(p)))
    else None

  def put(blockDigest: String, argsBytes: Array[Byte], result: ujson.Value): Unit =
    val (dir, file) = pathOf(blockDigest, argsBytes)
    Files.createDirectories(dir)
    Files.writeString(
      dir.resolve(file),
      result.render(),
      StandardOpenOption.CREATE,
      StandardOpenOption.TRUNCATE_EXISTING
    )

  private def pathOf(digest: String, args: Array[Byte]): (Path, String) =
    val digestValue = digest.stripPrefix("sha256:")
    val hash = BundledTools.sha256Hex(args)
    val dir = base.resolve(digestValue.substring(0, 2)).resolve(digestValue.substring(2, 4)).resolve(digestValue)
    (dir, s"$hash.json")
