# Runtime Filesystem

Host-backed filesystem capabilities for POSIX providers.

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
