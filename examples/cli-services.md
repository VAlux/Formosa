@import std/cli_services.md

### Flow: Main(name: string) -> result: string

@effects env.read, log.write
_ = logInfo("reading requested environment variable")
env = envGet(name)
result = if env.found then env.value else ""
