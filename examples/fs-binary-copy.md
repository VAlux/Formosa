@import std/runtime/fs.md

# Filesystem Binary Copy

Copies one file to another using raw bytes and returns the destination size.

### Flow: Main(src: string, dst: string) -> result: long
@effects fs.read, fs.write, fs.stat
raw = fsReadBytes(src)
_ = fsWriteBytes(dst, raw.content)
stat = fsStat(dst)
result = stat.size
