# Runtime Filesystem

Host-backed filesystem capabilities implemented with the Go standard library.

## Struct: FsStatResult
- ok: bool
- code: int
- exists: bool
- isFile: bool
- isDir: bool
- size: long

## Struct: FsReadTextResult
- ok: bool
- code: int
- content: string

## Struct: FsReadBytesResult
- ok: bool
- code: int
- content: bytes

## Struct: FsWriteResult
- ok: bool
- code: int
- bytesWritten: long

## Struct: FsOpResult
- ok: bool
- code: int

## Struct: FsPathResult
- ok: bool
- code: int
- path: string

### Builtin: fsStat(path: string) -> result: FsStatResult
@effects fs.stat
Returns metadata about `path`.
When `path` does not exist, returns `ok = true`, `exists = false`, and `code = 0`.

### Builtin: fsReadText(path: string) -> result: FsReadTextResult
@effects fs.read
Reads `path` as UTF-8 text.
Returns `ok = false` with a non-zero `code` when the file cannot be read or is not valid UTF-8.

### Builtin: fsWriteText(path: string, content: string) -> result: FsWriteResult
@effects fs.write
Writes `content` to `path` as UTF-8 text, replacing any existing file.

### Builtin: fsAppendText(path: string, content: string) -> result: FsWriteResult
@effects fs.append
Appends `content` to `path` as UTF-8 text, creating the file when needed.

### Builtin: fsReadBytes(path: string) -> result: FsReadBytesResult
@effects fs.read
Reads the raw bytes from `path`.

### Builtin: fsWriteBytes(path: string, content: bytes) -> result: FsWriteResult
@effects fs.write
Writes `content` to `path`, replacing any existing file.

### Builtin: fsAppendBytes(path: string, content: bytes) -> result: FsWriteResult
@effects fs.append
Appends `content` to `path`, creating the file when needed.

### Builtin: fsCurrentDir() -> result: FsPathResult
@effects fs.stat
Returns the current working directory.

### Builtin: fsCreateDir(path: string) -> result: FsOpResult
@effects fs.write
Creates one directory at `path`.
Returns `ok = true` when the directory already exists.

### Builtin: fsRemoveFile(path: string) -> result: FsOpResult
@effects fs.write
Removes a file at `path`.

### Builtin: fsRemoveDir(path: string) -> result: FsOpResult
@effects fs.write
Removes an empty directory at `path`.

### Builtin: fsRename(from: string, to: string) -> result: FsOpResult
@effects fs.write
Renames or moves `from` to `to`.

### Flow: fsExists(path: string) -> result: bool
@effects fs.stat
stat = fsStat(path)
result = stat.exists

### Flow: fsIsFile(path: string) -> result: bool
@effects fs.stat
stat = fsStat(path)
result = stat.exists and stat.isFile

### Flow: fsIsDir(path: string) -> result: bool
@effects fs.stat
stat = fsStat(path)
result = stat.exists and stat.isDir
