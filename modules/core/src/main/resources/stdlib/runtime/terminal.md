# Runtime Terminal

Host-backed terminal I/O capabilities.

### Builtin: printLine(line: string) -> unit
@effects terminal.write
Writes `line` to stdout followed by a newline.

### Builtin: terminalWrite(text: string) -> unit
@effects terminal.write
Writes `text` to stdout without adding a newline.

### Builtin: readLine(prompt: string) -> result: string
@effects terminal.read
Writes `prompt` to stdout and reads one line from stdin.

### Builtin: terminalEnableRaw() -> unit
@effects terminal.raw
Switches stdin into raw, non-echoing terminal mode for interactive key input.

### Builtin: readKey(timeoutMs: int) -> key: int
@effects terminal.read
Reads a single key byte from stdin and returns its numeric byte value.
Returns `-1` when no key is available before `timeoutMs` milliseconds elapse.

### Builtin: terminalRestore() -> unit
@effects terminal.raw
Restores the terminal mode saved by `terminalEnableRaw`.
