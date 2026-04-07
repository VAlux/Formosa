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
- p0: int
- p1: int
- p2: int
- p3: int
- p4: int
- p5: int
- p6: int
- p7: int
- p8: int
- p9: int
- p10: int
- p11: int
- p12: int
- p13: int
- p14: int
- p15: int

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

The board is 20 cells wide and 12 cells high. Positions are encoded as `y * width + x`. The snake starts in the middle moving right, with `dir = 1`, `length = 4`, and head position in `p0`. Direction constants are 0 for up, 1 for right, 2 for down, and 3 for left. Unused body slots from `p4` through `p15` must be `-1`. `running` must be `1` and `score` must be `0`.

Use `entropy` only to choose the initial food location. The food must be inside the board, must not overlap the initial snake body, and should be deterministic for a given entropy value.

- initGame(entropy=0) == {"running": 1, "width": 20, "height": 12, "score": 0, "length": 4, "dir": 1, "food": 0, "p0": 130, "p1": 129, "p2": 128, "p3": 127, "p4": -1, "p5": -1, "p6": -1, "p7": -1, "p8": -1, "p9": -1, "p10": -1, "p11": -1, "p12": -1, "p13": -1, "p14": -1, "p15": -1}
- initGame(entropy=5) == {"running": 1, "width": 20, "height": 12, "score": 0, "length": 4, "dir": 1, "food": 5, "p0": 130, "p1": 129, "p2": 128, "p3": 127, "p4": -1, "p5": -1, "p6": -1, "p7": -1, "p8": -1, "p9": -1, "p10": -1, "p11": -1, "p12": -1, "p13": -1, "p14": -1, "p15": -1}

### isRunning(state: SnakeState) -> bool
Returns true when `state.running` is non-zero and false otherwise.

- isRunning(state={"running": 1, "width": 20, "height": 12, "score": 0, "length": 4, "dir": 1, "food": 0, "p0": 130, "p1": 129, "p2": 128, "p3": 127, "p4": -1, "p5": -1, "p6": -1, "p7": -1, "p8": -1, "p9": -1, "p10": -1, "p11": -1, "p12": -1, "p13": -1, "p14": -1, "p15": -1}) == true
- isRunning(state={"running": 0, "width": 20, "height": 12, "score": 0, "length": 4, "dir": 1, "food": 0, "p0": 130, "p1": 129, "p2": 128, "p3": 127, "p4": -1, "p5": -1, "p6": -1, "p7": -1, "p8": -1, "p9": -1, "p10": -1, "p11": -1, "p12": -1, "p13": -1, "p14": -1, "p15": -1}) == false

### updateGame(state: SnakeState, key: int, entropy: int) -> SnakeState
Returns the next snake game state after one frame.

Inputs use raw byte key codes from `readKey`. `w` is 119 and means up. `d` is 100 and means right. `s` is 115 and means down. `a` is 97 and means left. `q` is 113 and means quit. `-1` means no key was pressed.

Ignore a turn command that would reverse directly into the snake's neck. If the key is `q`, return a copy of the state with `running = 0`.

If no key was pressed (`key == -1`) or the key is not a valid non-reversing movement command, keep the previous direction from `state.dir` and still advance one cell. Never leave the movement delta as `(0, 0)` for a running state.

Advance the head by one cell in the active direction. Positions are encoded as `y * width + x`. If the new head leaves the board or collides with any active body segment except the current head, return the updated state with `running = 0`. Otherwise shift the body positions forward. When the new head reaches `food`, increment `score`, grow `length` by one up to the fixed maximum of 16, and choose a new food location using `entropy`. The new food must be inside the board and must not overlap the active snake body. When the snake does not eat food, keep the length unchanged and drop the final tail segment.

Preserve `width` and `height`. Keep unused body slots as `-1`.

- updateGame(state={"running": 1, "width": 20, "height": 12, "score": 0, "length": 4, "dir": 1, "food": 0, "p0": 130, "p1": 129, "p2": 128, "p3": 127, "p4": -1, "p5": -1, "p6": -1, "p7": -1, "p8": -1, "p9": -1, "p10": -1, "p11": -1, "p12": -1, "p13": -1, "p14": -1, "p15": -1}, key=-1, entropy=42) == {"running": 1, "width": 20, "height": 12, "score": 0, "length": 4, "dir": 1, "food": 0, "p0": 131, "p1": 130, "p2": 129, "p3": 128, "p4": -1, "p5": -1, "p6": -1, "p7": -1, "p8": -1, "p9": -1, "p10": -1, "p11": -1, "p12": -1, "p13": -1, "p14": -1, "p15": -1}
- updateGame(state={"running": 1, "width": 20, "height": 12, "score": 0, "length": 4, "dir": 1, "food": 0, "p0": 130, "p1": 129, "p2": 128, "p3": 127, "p4": -1, "p5": -1, "p6": -1, "p7": -1, "p8": -1, "p9": -1, "p10": -1, "p11": -1, "p12": -1, "p13": -1, "p14": -1, "p15": -1}, key=97, entropy=42) == {"running": 1, "width": 20, "height": 12, "score": 0, "length": 4, "dir": 1, "food": 0, "p0": 131, "p1": 130, "p2": 129, "p3": 128, "p4": -1, "p5": -1, "p6": -1, "p7": -1, "p8": -1, "p9": -1, "p10": -1, "p11": -1, "p12": -1, "p13": -1, "p14": -1, "p15": -1}
- updateGame(state={"running": 1, "width": 20, "height": 12, "score": 0, "length": 4, "dir": 1, "food": 0, "p0": 130, "p1": 129, "p2": 128, "p3": 127, "p4": -1, "p5": -1, "p6": -1, "p7": -1, "p8": -1, "p9": -1, "p10": -1, "p11": -1, "p12": -1, "p13": -1, "p14": -1, "p15": -1}, key=119, entropy=42) == {"running": 1, "width": 20, "height": 12, "score": 0, "length": 4, "dir": 0, "food": 0, "p0": 110, "p1": 130, "p2": 129, "p3": 128, "p4": -1, "p5": -1, "p6": -1, "p7": -1, "p8": -1, "p9": -1, "p10": -1, "p11": -1, "p12": -1, "p13": -1, "p14": -1, "p15": -1}
- updateGame(state={"running": 1, "width": 20, "height": 12, "score": 0, "length": 4, "dir": 1, "food": 0, "p0": 130, "p1": 129, "p2": 128, "p3": 127, "p4": -1, "p5": -1, "p6": -1, "p7": -1, "p8": -1, "p9": -1, "p10": -1, "p11": -1, "p12": -1, "p13": -1, "p14": -1, "p15": -1}, key=113, entropy=42) == {"running": 0, "width": 20, "height": 12, "score": 0, "length": 4, "dir": 1, "food": 0, "p0": 130, "p1": 129, "p2": 128, "p3": 127, "p4": -1, "p5": -1, "p6": -1, "p7": -1, "p8": -1, "p9": -1, "p10": -1, "p11": -1, "p12": -1, "p13": -1, "p14": -1, "p15": -1}

### Effect: renderGame(state: SnakeState)
@effects console.write, terminal.raw
Renders the current snake game state to stdout as an ANSI terminal frame.

Clear the screen and move the cursor to the top-left before drawing. Draw a rectangular board with a border, the snake head as `@`, snake body as `o`, food as `*`, and empty cells as spaces. Display the score and a short controls hint under the board. If `state.running` is zero, also display a game-over message.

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
