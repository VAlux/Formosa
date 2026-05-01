# Runtime Environment

Host-backed environment variable capabilities.

## Struct: EnvGetResult

- found: bool
- value: string

### Builtin: envGet(name: string) -> result: EnvGetResult

@effects env.read
Reads an environment variable.
Returns `found = false` and an empty value when the variable is not defined.

### Builtin: envHas(name: string) -> result: bool

@effects env.read
Returns `true` when an environment variable is defined.

### Builtin: envSet(name: string, value: string) -> ok: bool

@effects env.write
Sets an environment variable for the current process and its future child processes.

### Builtin: envUnset(name: string) -> ok: bool

@effects env.write
Removes an environment variable from the current process environment.
