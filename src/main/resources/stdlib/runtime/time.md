# Runtime Time

Host-backed time capabilities.

### Builtin: sleepMs(ms: int) -> unit
@effects time.sleep
Sleeps for the requested number of milliseconds.

### Builtin: nowMs() -> result: long
@effects time.now
Returns a monotonic timestamp in milliseconds.

### Builtin: nowUnixMs() -> result: long
@effects time.now
Returns the current Unix epoch timestamp in milliseconds.
