package lang.model

/** Computes the on-disk relative path for an asset block's generated content, relative to the linked binary's
  * directory. Backend-agnostic: the filename is `<sanitized-name>.<extension>` and the optional `outputPath`
  * (from the block's `@path` directive) prefixes it as a subdirectory.
  *
  * The sanitizer keeps ASCII letters, digits, underscore, and hyphen unchanged and replaces any other character with
  * an underscore so the resulting name is safe across mainstream filesystems.
  */
object AssetPaths:
  def sanitizeFilename(name: String): String =
    val sanitized = name.map { character =>
      if character.isLetterOrDigit || character == '_' || character == '-' || character == '.' then character
      else '_'
    }

    if sanitized.isEmpty then "asset" else sanitized

  def filename(name: String, contentType: AssetContentType): String =
    s"${sanitizeFilename(name)}.${contentType.extension}"

  def relativePath(name: String, contentType: AssetContentType, outputPath: String): String =
    val file = filename(name, contentType)
    val dir = outputPath.trim.stripSuffix("/").stripPrefix("./")
    if dir.isEmpty then file else s"$dir/$file"
