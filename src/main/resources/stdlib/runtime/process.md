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
In this v1 provider, standard error is not captured separately and `err` is empty.
