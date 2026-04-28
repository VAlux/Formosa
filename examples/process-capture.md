@import std/runtime/process.md

# Process Capture

Runs a shell command and returns captured standard output.

### Flow: Main(command: string) -> result: string
@effects process.spawn
run = processRunCapture(command)
result = run.out
