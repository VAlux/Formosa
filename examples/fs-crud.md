@import std/runtime/fs.md

# Filesystem CRUD

Creates a directory, writes a file, renames it, checks it, and removes both artifacts.

### Flow: Main(dir: string, first: string, second: string) -> result: bool
@effects fs.stat, fs.write
created = fsCreateDir(dir)
fsWriteText(first, "formosa")
renamed = fsRename(first, second)
isFile = fsIsFile(second)
removedFile = fsRemoveFile(second)
removedDir = fsRemoveDir(dir)
result = created.ok and renamed.ok and isFile and removedFile.ok and removedDir.ok
