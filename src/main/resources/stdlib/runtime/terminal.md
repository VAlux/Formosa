# Runtime Terminal

Host-backed terminal I/O capabilities.

### Builtin: printLine(line: string) -> unit
@effects terminal.write
Writes `line` to stdout followed by a newline.

### Builtin: terminalEnableRaw() -> unit
@effects terminal.raw
Enters raw terminal mode when stdin is a terminal.

### Builtin: terminalRestore() -> unit
@effects terminal.raw
Restores terminal mode when raw terminal mode was enabled.

### Builtin: readKey(timeoutMs: int) -> result: int
@effects terminal.read
Reads one byte from stdin and returns its integer byte value. Returns `-1` when no key is available before the timeout.
