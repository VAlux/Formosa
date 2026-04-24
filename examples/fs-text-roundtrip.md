@import std/runtime/fs.md

# Filesystem Text Roundtrip

Writes text to a file, appends more text, then reads it back.

### Flow: Main(path: string, suffix: string) -> result: string
@effects fs.write, fs.append, fs.read
_ = fsWriteText(path, "Hello")
_ = fsAppendText(path, suffix)
read = fsReadText(path)
result = read.content
