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
| Comparing structs and arrays in flows | `==` works on them in tests only | Allow `==` and `!=` | S | [2](../roadmap/02-generics.md) |
| Ordering strings | `<` accepts numbers only, so text can't be sorted | Allow it, by code point | S | [2](../roadmap/02-generics.md) |
| Bitwise operators (Pong) | Digit bitmaps are unpacked with division and remainder | Functions such as `bitAnd` and `shiftRight` first, operators later | S | [6](../roadmap/06-core-library.md) |
| Enums in blocks and JSON codecs (Pong) | `rallyCall` takes three scalars instead of a game state. Levels need a hand-written decoder. | Allow them in blocks. Derive the text form of an enum. | M | [3](../roadmap/03-enum-values.md) |
| Optional values and errors | Every builtin has its own `ok` and `code` struct, and nothing makes you check them | Enums with payloads, giving `Option` and `Result` | L | [3](../roadmap/03-enum-values.md) |
| Optional and named `Main` arguments (Pong) | `formosa run main.fz` prints a usage line because both arguments are required | Default values, `--flags` and generated help | M | [8](../roadmap/08-everyday-programs.md) |
| Loops in tests (Pong) | `expect` works only at the top level of a test, so checks over many seeds need extra flows | Allow it in loops, or add property tests with `forall seed: int` | M | Any time |
| One shared namespace | Two imported modules can't use the same name, so every library addition can break programs | Module prefixes such as `string.length`. **Do this before the library grows much.** | M | [5](../roadmap/05-module-names.md) |

### Gaps in proofs

Planned in [milestone 9](../roadmap/09-wider-proofs.md).

- **Standard library functions can't be used in proofs** (Pong). `clamp` has no `@ensures`, so Pong declares its own
  `within` block with the same behavior and ships its code. This is the cheapest large improvement in this report.
- **`/` and `%` are unsupported** (Pong). The path prediction is proven, but the travel time and paddle zones around it aren't.
- **Results must be scalars** (Pong). `moveBall` returns a game, so "the score never goes down" can't be stated. Allow
  contracts such as `@ensures result.score[0] >= game.score[0]`.
- **`while` can't be proven.** Only the annotated `loop` form can.

## 2. Standard library

**How** shows the cheapest way to build each item. *Flow* and *block* need no runtime work. *Builtin* needs a Go runtime
function and an effect.

### First: small additions with wide use

Planned in [milestone 6](../roadmap/06-core-library.md).

| Module | Add | How | Why |
| --- | --- | --- | --- |
| `int`, `long` | Contracts on `abs`, `min`, `max`, `clamp` and `between`, stored with proofs. `sign`, `pow`, `gcd`, `wrapIndex`. | Block | Makes them usable in proofs. Pong has its own copy of `clamp`. |
| `string` | `stringLength`, `substring`, `charAt`, `indexOf`, `startsWith`, `endsWith`, `replaceString`, `toUpper`, `toLower` | Block | **There is no way to get the length of a string.** Pong pads text to fixed widths because it can't center it. |
| `string` | `parseInt`, `parseLong`, `parseDouble`, `parseBool`, returning `ok` and `value` | Block | Every program that reads input needs these |
| `string` | `displayWidth`, `padCenter`, `padWith`, `formatDuration`, `zeroPad` | Block | Padding counts code points, so wide characters break columns. The focus timer builds its clock text by hand. |
| `math` | `sqrt`, `floor`, `ceil`, `round`, `sin`, `cos`, `atan2`, `log`, and conversions between `int`, `long`, `float` and `double` | Block | **There is no conversion between whole numbers and decimals.** That was one reason to write Pong's physics in integers. |
| `random` | `nextSeed(seed)`, `randomFrom(seed, low, high)`, `shuffleFrom` | Block | Pure, seeded numbers make games and simulations testable. Pong writes its own generator. |
| `bits` | `bitAnd`, `bitOr`, `bitXor`, `shiftLeft`, `shiftRight` | Block | Bitmaps, flags and hashing |

### Second: a terminal toolkit

Planned in [milestone 7](../roadmap/07-terminal-toolkit.md).

Snake, the focus timer and Pong each solve the same problems separately.

| Module | Add | How | What programs do today |
| --- | --- | --- | --- |
| `terminal/style` | `color`, `background`, `bold`, `dim`, `stripStyle`, plus `NO_COLOR` support | Flow, `env.read` | Copy escape codes. `paint` in the timer and `colored` in Pong are the same function. |
| `terminal/screen` | `enterFullScreen`, `leaveFullScreen`, `moveCursor`, `clearLine`, `frame(text)` for flicker-free drawing | Flow | Copy six different escape codes between examples |
| `terminal/keys` | `readKeyEvent(timeoutMs)` with an enum of `Char`, `Up`, `Down`, `Enter`, `Escape`, `Backspace` and modifiers | Builtin | `readKey` returns single bytes, so Pong includes a 40-line decoder |
| `terminal/keys` | Key release events, where the terminal supports the kitty keyboard protocol | Builtin | Pong's paddle can't tell when a key is released, so it moves until told to stop |
| `terminal/canvas` | A pixel grid drawn with half blocks, `setPixel`, `fillRect`, `drawText` and large digits | Flow over lists | The timer and Pong both contain the same digit bitmaps and drawing code |
| `terminal` | `terminalSize` without starting a process | Builtin change | It runs `stty` on every call, so Pong only checks twice a second |
| `terminal` | `selectOption`, `confirm`, `readSecret`, `progressBar`, `table` | Flow, builtin | Nothing available |
| `terminal` | `bell`, `setTitle`, mouse events | Flow, builtin | Raw escape codes |
| `time/loop` | `fixedSteps(clock, now, stepMs)` | Flow | Pong and the timer each handle elapsed time, sleep gaps and leftover milliseconds by hand |

### Third: everyday programs

Planned in [milestone 8](../roadmap/08-everyday-programs.md).

| Module | Add | How | Notes |
| --- | --- | --- | --- |
| `fs` | `listDir`, `walkDir`, `copyFile`, `createDirs`, `tempFile`, `writeAtomic` | Builtin | Pong can lose its record if stopped while writing. |
| `path` | `joinPath`, `baseName`, `dirName`, `extension`, `homeDir`, `configDir`, `dataDir` | Block, builtin | Pong saves in the current directory because there is no standard place |
| `args` | Flags, subcommands and help text | Compiler, flow | Goes with named `Main` arguments |
| `time` | `parseTime`, `formatUtc`, durations, date arithmetic and weekdays | Block, builtin | `formatLocalTime` has four fixed layouts and nothing reads a date |
| `http/client` | `httpGet`, `httpPost`, headers, timeouts and status | Builtin | Programs run `curl` through a shell today |
| `http` server | Query and form parsing, route patterns, cookies, response headers, concurrent requests | Builtin, block | One request at a time, with a fixed set of response headers |
| `process` | `processExec(program, args)`, input, timeout, streaming output | Builtin | `processRun` goes through a shell, so quoting mistakes can run unintended commands |
| `encoding` | JSON for enums, optional fields and unknown shapes. CSV, base64, hex, URL encoding. | Compiler, block | Only derived JSON exists |
| `crypto` | `sha256`, `hmac`, `randomBytes`, `uuid`, `constantTimeEquals` | Block, builtin | Blocks can't import Go's `crypto` |
| `regex` | `matches`, `findFirst`, `replaceAll` | Block | Blocks can't import Go's `regexp` |
| `log` | Levels, fields and JSON output | Builtin | Three plain functions today |

### Later: needs language work first

| Module | Add | Waiting for |
| --- | --- | --- |
| `list`, `map`, `set` | Sorting, searching, grouping, `splitString`, `joinStrings` | Generic flows and blocks. `splitString` and `joinStrings` can be written now |
| `option`, `result` | Shared error handling | Enums with payloads |
| `concurrency` | Timers, background tasks, channels | A design for effects across tasks |
| `sqlite` | Embedded storage | A decision about dependencies outside Go's standard library |
| `net` | TCP, UDP and WebSocket clients and servers | Concurrency. Would allow two-player Pong over a network. |
| `audio` | Tones and sound files | A dependency decision. The bell character works until then. |
| `test` | Fake clock, random numbers, keys and files | A way to replace effects in tests. Pong's terminal loop is untested for this reason. |

## 3. What worked well

- **Proofs were quick and useful.** All 10 contracted flows were proven at the first attempt, with no assumptions left.
- **`implement` made blocks practical without a model.** One block is proven and the other is checked by its examples.
- **Struct updates, exhaustive `match` and inferred effects** kept the game rules short and separate from the terminal.
- **Pure flows allowed complete matches as tests.** 150 matches between the autopilot and the computer run with the suite.
- **The packaged CLI includes Go and Z3.** The skill didn't say so, which led to pointless checks at the start of this work.
  The skill and `AGENTS.md` now explain it.

## How this was checked

The missing syntax was reproduced with small programs on the installed 0.0.1.4 CLI. Library gaps come from reading the bundled
modules. Sizes are estimates.
