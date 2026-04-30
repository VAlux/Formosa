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
