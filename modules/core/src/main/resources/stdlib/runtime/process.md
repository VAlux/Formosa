# Runtime Process

Host-backed child process capabilities.

## Struct: ProcessRunResult

- ok: bool
- code: int
- out: string
- err: string

### Builtin: processRun(command: string) -> result: ProcessRunResult

@effects process.spawn
Runs `command` through the host shell and waits for it to finish.
Captures standard output in `out`.
In this v1 runtime function, standard error is not captured separately and `err` is empty.

### Builtin: processRunCapture(command: string) -> result: ProcessRunResult

@effects process.spawn
Runs `command` through the host shell and waits for it to finish.
Captures standard output in `out` and standard error in `err`.

### Builtin: processExit(code: int) -> unit

@effects process.exit
Terminates the current process with `code`.
