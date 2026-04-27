# Runtime Logging

Host-backed diagnostic logging capabilities.

### Builtin: logInfo(message: string) -> unit

@effects log.write
Writes an informational log line to stderr.

### Builtin: logWarn(message: string) -> unit

@effects log.write
Writes a warning log line to stderr.

### Builtin: logError(message: string) -> unit

@effects log.write
Writes an error log line to stderr.
