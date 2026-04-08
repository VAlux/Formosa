# Console Snake

This example demonstrates an interactive terminal program written as a Formosa flow.

Most behavior is delegated to LLM-compiled blocks:

- `initGame` creates the initial game state.
- `isRunning` decides whether the loop should continue.
- `updateGame` handles input, movement, collisions, scoring, and food placement.
- `renderGame` draws the board to the terminal.

The flow itself only wires together runtime-backed input, timing, randomness, and terminal mode management.

Controls: use `w`, `a`, `s`, `d` to move and `q` to quit.

## Struct: SnakeState
- running: int
- width: int
- height: int
- score: int
- length: int
- dir: int
- food: int
- segments: [int: 32]

### Builtin: terminalEnableRaw() -> unit
@effects terminal.raw
@provider terminal
Enters raw terminal mode when stdin is a terminal.

### Builtin: terminalRestore() -> unit
@effects terminal.raw
@provider terminal
Restores terminal mode when raw terminal mode was enabled.

### Builtin: readKey(timeoutMs: int) -> result: int
@effects terminal.read
@provider terminal
Reads one byte from stdin and returns its integer byte value. Returns -1 when no key is available before the timeout.

### Builtin: sleepMs(ms: int) -> unit
@effects time.sleep
@provider time
Sleeps for the requested number of milliseconds.

### Builtin: randomInt() -> result: int
@effects random
@provider random
Returns a pseudo-random integer.

### initGame(entropy: int) -> SnakeState
Creates the initial snake game state.

The board is 20 cells wide and 12 cells high. Positions are encoded as `y * width + x`.
The snake starts in the middle moving right, with `dir = 1`, `length = 4`, and head position in `segments[0]`.
Direction constants are 0 for up, 1 for right, 2 for down, and 3 for left.
The initial body occupies `segments[0]` through `segments[3]`.
Unused body slots from `segments[4]` through `segments[15]` must be `-1`. `running` must be `1` and `score` must be `0`.

Use `entropy` only to choose the initial food location. The food must be inside the board, must not overlap the initial snake body, and should be deterministic for a given entropy value.

### isRunning(state: SnakeState) -> bool
Returns true when `state.running` is non-zero and false otherwise.

### updateGame(state: SnakeState, key: int, entropy: int) -> SnakeState
Returns the next snake game state after one frame.

Inputs use raw byte key codes from `readKey`. 
- `w` is 119 and means up. 
- `d` is 100 and means right. 
- `s` is 115 and means down. 
- `a` is 97 and means left. 
- `q` is 113 and means quit. 
- `-1` means no key was pressed.

Ignore a turn command that would reverse directly into the snake's neck. If the key is `q`, return a copy of the state with `running = 0`.
If no key was pressed (`key == -1`) or the key is not a valid non-reversing movement command, keep the previous direction from `state.dir` and still advance one cell.
Never leave the movement delta as `(0, 0)` for a running state.
Advance the head by one cell in the active direction. Positions are encoded as `y * width + x`.
If the new head leaves the board or collides with any active body segment in `state.segments[1]` through `state.segments[state.length - 1]`, return the updated state with `running = 0`.
Otherwise shift `state.segments` forward so the new head becomes `segments[0]` and each active body segment moves to the next index.
When the new head reaches `food`, increment `score`, grow `length` by one, and choose a new food location using `entropy`.
The new food must be inside the board and must not overlap the active snake body. When the snake does not eat food, keep the length unchanged and set the now-unused tail slot to `-1`.
Preserve `width` and `height`. Keep all inactive entries in `segments` as `-1`.
If the snake collides with a wall - return the updated state with `running = 0`.
If the user gets to the length of the snake = 10 - display the congratulations message: "You win!" and return the updated state with `running = 0`.

### Effect: renderGame(state: SnakeState)
@effects console.write, terminal.raw
Renders the current snake game state to stdout as an ANSI terminal frame.

Clear the screen and move the cursor to the top-left before drawing. 
- Draw a rectangular board with a border
- Walls as `#`
- `state.segments[0]` as `@` (snake head) 
- active snake body entries `state.segments[1]` through `state.segments[state.length - 1]` as `o`
- food as `*`
- empty cells as spaces. 

Display the score and a short controls hint under the board. 
If `state.running` is zero, also display a game-over message.

### Flow: Main() -> unit
@effects! console.write, terminal.raw, terminal.read, time.sleep, random
_ = terminalEnableRaw()
seed = randomInt()
var state = initGame(seed)
_ = renderGame(state)
while isRunning(state):
  key = readKey(80)
  nextSeed = randomInt()
  state := updateGame(state, key, nextSeed)
  _ = renderGame(state)
  _ = sleepMs(70)
_ = terminalRestore()
