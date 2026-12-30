# Batteries included: what Formosa needs next

Building [console pong](../../examples/console-pong/README.md) (six modules, about 840 lines, 2026-12-25, Formosa 0.0.1.4)
showed what the standard library and the language still lack. Items marked **Pong** got in the way during that work. The rest
come from comparing the library with what everyday command-line tools, services and games need.

This page lists only what is still open. The [roadmap](../../ROADMAP.md) sets the order and links to a specification for each
milestone. Finished work is in the [changelog](../../CHANGELOG.md).

## 1. Gaps in the language

### Missing language features

| Gap | Effect on Pong | Suggestion | Size | Milestone |
| --- | --- | --- | --- | --- |
| Array updates (Pong) | `[score[0] + 1, score[1]]` works for two items and not for fifty | `{score with [i]: value}` | M | Any time |
| Comparing structs, arrays and lists in flows | `==` works on them in tests only | Allow `==` and `!=` | S | [2](../roadmap/02-generics.md) |
| Ordering strings | `<` accepts numbers only, so text can't be sorted | Allow it, by code point | S | [2](../roadmap/02-generics.md) |
| Bitwise operators (Pong) | Digit bitmaps are unpacked with division and remainder | Functions such as `bitAnd` and `shiftRight` first, operators later | S | [6](../roadmap/06-core-library.md) |
| Enums in JSON codecs, builtins and `Main` (Pong) | Levels need a hand-written decoder | Derive the text form of an enum | M | [3](../roadmap/03-enum-values.md) |
| Optional values and errors | Every builtin has its own `ok` and `code` struct, and nothing makes you check them | Enums with payloads, giving `Option` and `Result` | L | [3](../roadmap/03-enum-values.md) |
| Optional and named `Main` arguments (Pong) | `formosa run main.fz` prints a usage line because both arguments are required | Default values, `--flags` and generated help | M | [8](../roadmap/08-everyday-programs.md) |
| Loops in tests (Pong) | `expect` works only at the top level of a test, so checks over many seeds need extra flows | Allow it in loops, or add property tests with `forall seed: int` | M | Any time |

### Gaps in proofs

Planned in [milestone 9](../roadmap/09-wider-proofs.md).

- **`/` and `%` are unsupported** (Pong). The path prediction is proven, but the travel time and paddle zones around it aren't.
- **Results must be scalars** (Pong). `moveBall` returns a game, so "the score never goes down" can't be stated. Allow
  contracts such as `@ensures result.score[0] >= game.score[0]`.
- **`while` can't be proven.** Only the annotated `loop` form can.

## 2. Standard library

**How** shows the simplest way to build each item. A *flow* needs no runtime work. A *builtin* needs a Go runtime function, and
an effect if it does any I/O. New functions go into [named modules](../roadmap/05-module-names.md).

### First: small additions with wide use

Planned in [milestone 6](../roadmap/06-core-library.md).

| Module | Add | How | Why |
| --- | --- | --- | --- |
| `ints`, `longs` | `sign`, `pow`, `gcd`, `wrapIndex` | Flow | Small helpers that programs copy |
| `strings` | `slice`, `charAt`, `indexOf`, `startsWith`, `endsWith`, `replace`, `toUpper` | Flow, builtin | Only length, trim, contains, lowercase, padding and lines exist. The rest needs a detour through `characters(text)`. |
| `strings` | `split`, `join` | Flow, builtin | Only lines can be split today |
| `strings` | `parseInt`, `parseLong`, `parseDouble`, `parseBool`, returning an `Option` | Builtin | Every program that reads input needs these. They wait for [milestone 3](../roadmap/03-enum-values.md). |
| `strings` | `displayWidth`, `padCenter`, `padWith`, `formatDuration`, `zeroPad` | Flow, builtin | Padding counts code points, so wide characters break columns. The focus timer builds its clock text by hand. |
| `maths` | `sqrt`, `floor`, `ceil`, `round`, `sin`, `cos`, `atan2`, `log`, and conversions between `int`, `long`, `float` and `double` | Builtin | **There is no conversion between whole numbers and decimals.** That was one reason to write Pong's physics in integers. |
| `randoms` | `nextSeed(seed)`, `between(seed, low, high)`, `shuffle` | Flow | Pure, seeded numbers make games and simulations testable. Pong writes its own generator. |
| `bits` | `bitAnd`, `bitOr`, `bitXor`, `shiftLeft`, `shiftRight` | Builtin | Bitmaps, flags and hashing |

### Second: a terminal toolkit

Planned in [milestone 7](../roadmap/07-terminal-toolkit.md).

Snake, the focus timer and Pong each solve the same problems separately.

| Module | Add | How | What programs do today |
| --- | --- | --- | --- |
| `styles` | `color`, `background`, `bold`, `dim`, `stripStyle`, plus `NO_COLOR` support | Flow, `env.read` | Copy escape codes. `paint` in the timer and `colored` in Pong are the same function. |
| `screens` | `enterFullScreen`, `leaveFullScreen`, `moveCursor`, `clearLine`, `frame(text)` for flicker-free drawing | Flow | Copy six different escape codes between examples |
| `keys` | `readKeyEvent(timeoutMs)` with an enum of `Char`, `Up`, `Down`, `Enter`, `Escape`, `Backspace` and modifiers | Builtin | `readKey` returns single bytes, so Pong includes a 40-line decoder |
| `keys` | Key release events, where the terminal supports the kitty keyboard protocol | Builtin | Pong's paddle can't tell when a key is released, so it moves until told to stop |
| `canvases` | A pixel grid drawn with half blocks, `setPixel`, `fillRect`, `drawText` and large digits | Flow over lists | The timer and Pong both contain the same digit bitmaps and drawing code |
| `terminal` | `terminalSize` without starting a process | Builtin change | It runs `stty` on every call, so Pong only checks twice a second |
| `terminal` | `selectOption`, `confirm`, `readSecret`, `progressBar`, `table` | Flow, builtin | Nothing available |
| `terminal` | `bell`, `setTitle`, mouse events | Flow, builtin | Raw escape codes |
| `times` | `fixedSteps(clock, now, stepMs)` | Flow | Pong and the timer each handle elapsed time, sleep gaps and leftover milliseconds by hand |

### Third: everyday programs

Planned in [milestone 8](../roadmap/08-everyday-programs.md).

| Module | Add | How | Notes |
| --- | --- | --- | --- |
| `files` | `listDir`, `walkDir`, `copyFile`, `createDirs`, `tempFile`, `writeAtomic` | Builtin | Pong can lose its record if stopped while writing. |
| `paths` | `joinPath`, `baseName`, `dirName`, `extension`, `homeDir`, `configDir`, `dataDir` | Flow, builtin | Pong saves in the current directory because there is no standard place |
| `args` | Flags, subcommands and help text | Compiler, flow | Goes with named `Main` arguments |
| `time` | `parseTime`, `formatUtc`, durations, date arithmetic and weekdays | Flow, builtin | `formatLocalTime` has four fixed layouts and nothing reads a date |
| `http/client` | `httpGet`, `httpPost`, headers, timeouts and status | Builtin | Programs run `curl` through a shell today |
| `http` server | Query and form parsing, route patterns, cookies, response headers, concurrent requests | Builtin, flow | One request at a time, with a fixed set of response headers |
| `processes` | `processExec(program, args)`, input, timeout, streaming output | Builtin | `processRun` goes through a shell, so quoting mistakes can run unintended commands |
| `encoding` | JSON for enums, optional fields and unknown shapes. CSV, base64, hex, URL encoding. | Compiler, flow, builtin | Only derived JSON exists |
| `crypto` | `sha256`, `hmac`, `randomBytes`, `uuid`, `constantTimeEquals` | Builtin | Nothing available |
| `regex` | `matches`, `findFirst`, `replaceAll` | Builtin | Nothing available |
| `log` | Levels, fields and JSON output | Builtin | Three plain functions today |

### Later: needs language work first

| Module | Add | Waiting for |
| --- | --- | --- |
| `lists`, `maps`, `sets` | Searching, grouping and lookup. [Sorting](../roadmap/06-core-library.md#sorting) can come earlier | Generic flows |
| `options`, `results` | Shared error handling | Enums with payloads |
| `concurrency` | Timers, background tasks, channels | A design for effects across tasks |
| `sqlite` | Embedded storage | A decision about dependencies outside Go's standard library |
| `net` | TCP, UDP and WebSocket clients and servers | Concurrency. Would allow two-player Pong over a network. |
| `audio` | Tones and sound files | A dependency decision. The bell character works until then. |
| `test` | Fake clock, random numbers, keys and files | A way to replace effects in tests. Pong's terminal loop is untested for this reason. |

## 3. What worked well

- **Proofs were quick and useful.** The contracted flows were proven at the first attempt, with no assumptions left.
- **Struct updates, exhaustive `match` and inferred effects** kept the game rules short and separate from the terminal.
- **Pure flows allowed complete matches as tests.** 150 matches between the autopilot and the computer run with the suite.
- **The packaged CLI includes Go and Z3.** The skill didn't say so, which led to pointless checks at the start of this work.
  The skill and `AGENTS.md` now explain it.

## How this was checked

The missing syntax was reproduced with small programs, last on `master` on 2026-12-30. Library gaps come from reading the bundled
modules. Sizes are estimates.
