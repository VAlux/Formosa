# Standard library

Import the module with `@import` and its exact path. Call functions without a module prefix. The
compiler includes the sources. To inspect declarations for your installed version, parse a small
`.fz` file that imports the module and read the signatures, descriptions and effects in the output.

## Pure foundation

`std/foundation.fz` imports both of these modules. Choose the narrower path to avoid name conflicts.

| Module | Arguments in order | Functions | Return |
| --- | --- | --- | --- |
| `std/foundation/int.fz` | one int | `inc`, `dec`, `abs` | int |
| | two ints | `add`, `sub`, `mul`, `div`, `mod`, `min`, `max` | int |
| | two ints | `eq`, `neq`, `lt`, `lte`, `gt`, `gte` | bool |
| | value, lower, upper as ints | `clamp` | int |
| | value, lower, upper as ints | `between` | bool |
| `std/foundation/string.fz` | two strings | `eqString`, `neqString` | bool |
| | one string | `isEmptyString` | bool |
| | two strings | `concatString` | string |

`div` truncates toward zero. Both `div` and `mod` return zero for a zero divisor. `between` and
`clamp` include the endpoints and normalize reversed bounds. String equality is exact. Whitespace is
nonempty. There is no general number-to-string conversion in these modules. A pure block can format a
number, or a scalar `Main` output can print it directly.

## Runtime

Use `std/runtime.fz` for all runtime modules, or `std/cli_services.fz` for all except HTTP.
Individual imports use `std/runtime/<module>.fz`, for example `@import std/runtime/terminal.fz`.
The tables give call shapes and exact effect names for explicit `@effects` lists.

| Module | Calls | Result | Effect |
| --- | --- | --- | --- |
| terminal | `printLine(text)`, `terminalWrite(text)` | unit, with or without a newline respectively | terminal.write |
| terminal | `readLine(prompt)` | string | terminal.read |
| terminal | `readKey(timeoutMs)` | int byte or -1 on timeout | terminal.read |
| terminal | `terminalEnableRaw()`, `terminalRestore()` | unit | terminal.raw |
| log | `logInfo(message)`, `logWarn(message)`, `logError(message)` | unit, writes to stderr | log.write |
| env | `envGet(name)` | EnvGetResult with found and value | env.read |
| env | `envHas(name)` | bool | env.read |
| env | `envSet(name, value)`, `envUnset(name)` | bool | env.write |
| time | `nowMs()`, `nowUnixMs()` | long, monotonic or Unix milliseconds respectively | time.now |
| time | `sleepMs(ms)` | unit | time.sleep |
| random | `randomInt()`, `randomIntBetween(lower, upper)` | int, bounds inclusive | random |
| process | `processRun(command)`, `processRunCapture(command)` | ProcessRunResult with ok, code, out, err | process.spawn |
| process | `processExit(code)` | unit | process.exit |
| http | [Listen, accept, read, respond and close](web.md) | varies | http.* |

Use strings for text and `int` for timeouts, sleep durations, exit codes and random bounds. Restore raw
mode on exit. Process commands run through a shell. Avoid interpolating untrusted input. Only
`processRunCapture` captures stderr separately. Check `.ok` and the integer `.code`.

## Filesystem

`@import std/runtime/fs.fz` provides these operations. Paths are strings. Results other than the
Boolean helpers carry `ok: bool` and `code: int`. Check `.ok` before reading the other fields.

| Calls | Result and additional fields | Effect |
| --- | --- | --- |
| `fsStat(path)` | FsStatResult with exists, isFile, isDir, size (long) | fs.stat |
| `fsExists(path)`, `fsIsFile(path)`, `fsIsDir(path)` | bool | fs.stat |
| `fsCurrentDir()` | FsPathResult with path | fs.stat |
| `fsReadText(path)` | FsReadTextResult with content (UTF-8 string) | fs.read |
| `fsReadBytes(path)` | FsReadBytesResult with content (bytes) | fs.read |
| `fsWriteText(path, content)`, `fsWriteBytes(path, content)` | FsWriteResult with bytesWritten (long) | fs.write |
| `fsAppendText(path, content)`, `fsAppendBytes(path, content)` | FsWriteResult with bytesWritten (long) | fs.append |
| `fsCreateDir(path)`, `fsRemoveDir(path)`, `fsRemoveFile(path)`, `fsRename(from, to)` | FsOpResult | fs.write |

A missing path can have `ok = true` and `exists = false` from `fsStat`. Writes replace the file and appends
create it if needed. This example keeps the choice of display text testable without touching the filesystem.

```fz
@import std/runtime/fs.fz
@import std/runtime/terminal.fz

flow display(ok: bool, content: string) -> text: string
  text = if ok then content else "Read failed"

  test read failed
    expect display(false, "") == "Read failed"

  test empty file
    expect display(true, "") == ""

flow Main(path: string) -> unit
  @effects fs.read, terminal.write
  file = fsReadText(path)
  printLine(display(file.ok, file.content))
```
