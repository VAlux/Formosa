@import runtime/env.md
@import runtime/log.md

### Flow: Main(name: string) -> result: string

@effects env.read, log.write
logInfo("reading requested environment variable")
env = envGet(name)
result = if env.found then env.value else ""
