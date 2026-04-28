@import std/runtime/terminal.md

# Terminal Prompt

Prompts for a name and greets it.

### Flow: Main() -> unit
@effects terminal.read, terminal.write
name = readLine("Name: ")
terminalWrite("Hello, ")
printLine(name)
