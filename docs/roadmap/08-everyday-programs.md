# Milestone 8: everyday programs

Small command-line tools and services should work without calling `curl`, `find` or a shell.

**Needs** [enums with values](03-enum-values.md), because most of these functions can fail, and
[module names](05-module-names.md). [Back to the roadmap](../../ROADMAP.md)

The full list is in [batteries included](../plans/batteries-included.md#third-everyday-programs).

## Contents

| Area | First version | Why it matters |
| --- | --- | --- |
| Processes | `processes.run(program, arguments)` with input, a timeout and captured output | `processRun` goes through a shell, so a quoting mistake can run an unintended command. **Do this first** |
| Files | `list`, `walk`, `copy`, `createFolders`, `writeSafely` | Pong can lose its record if it's stopped while writing |
| Paths | `join`, `baseName`, `folder`, `extension`, and the user's configuration and data folders | Programs save in the current folder today |
| Arguments | Default values, `--name value` for `Main` inputs and generated `--help` | `Main` requires every argument, in order |
| HTTP client | `get`, `post`, headers, a timeout and a size limit | Programs call `curl` |
| HTTP server | Query and form values, route patterns, response headers, and several requests at once | One request at a time today |
| Dates | Parse, format, add and compare, with the time zone always given | Nothing reads a date |
| Data | CSV, base64, hex and URL encoding | Only derived JSON exists |

## Rules for all of them

- Return `Result` with an enum of causes, such as `NotFound` or `Denied`, instead of a number.
- Give each function its own effect name, so `report` shows what a program can do.
- Set a timeout and a size limit by default for anything that reads from a network or a process.
- Write runtime functions with the Go standard library only.

## Arguments for `Main`

```fz
flow Main(name: string, times: int = 1, loud: bool = false) -> unit
```

This gives `greet Ada --times 3 --loud`. Inputs without a default stay positional, so existing programs keep working. The help
text comes from the signature.

**Decision to confirm:** default values only for `Main`, or for every flow? I recommend only `Main`. Defaults elsewhere hide
arguments that a reader should see.

## Order of work

Processes, files and paths, arguments, HTTP client, data and dates, then the HTTP server. Each can be released alone. The server
is last because several requests at once need a rule for effects that run at the same time.

## Checks

- Tests use temporary folders, a local server and programs that ship with the test suite. None needs the network.
- A file name with spaces, quotes and a line break passes through `processes.run` unchanged.
- Stopping a program during `writeSafely` leaves either the old file or the new one.
- Build two programs from [the showcase list](../../SHOWCASE.md) that need a shell today, such as the backup keeper and the
  uptime watcher, without one.

## Out of scope

Databases, WebSockets, sound and programs that run in the background. They need a decision about dependencies outside Go's
standard library, or a design for tasks that run at the same time.
