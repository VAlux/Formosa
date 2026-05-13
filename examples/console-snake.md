@import std/runtime/terminal.md
@import std/runtime/time.md
@import std/runtime/random.md

# Console Snake

Interactive console snake game.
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

### initGame(entropy: int) -> SnakeState
Creates the initial snake game state.
The board is 20 cells wide and 10 cells high. Positions are encoded as `y * width + x`.
The snake starts in the middle moving right, with `dir = 1`, `length = 4`, and head position in `segments[0]`.
Direction constants are 0 for up, 1 for right, 2 for down, and 3 for left.
The initial body occupies `segments[0]` through `segments[3]`.
`running` must be `1` and `score` must be `0`.
Use `entropy` only to choose the initial food location.
The food must be inside the board, must not overlap the initial snake body, and should be deterministic for a given entropy value.

### isRunning(state: SnakeState) -> bool
Returns true when `state.running` is non-zero and false otherwise.

### updateGame(state: SnakeState, key: int, entropy: int) -> SnakeState
Returns the next snake game state after one frame.
Inputs use raw byte key codes from `readKey`.
Use the following keys and their corresponding key codes:
- `w` means up.
- `d` means right.
- `s` means down.
- `a` means left.
- `q` means quit.
- `-1` means no key was pressed.
Ignore a turn command that would reverse directly into the snake's neck. If the key is `q`, return a copy of the state with `running = 0`.
If no key was pressed (`key == -1`) or the key is not a valid non-reversing movement command, keep the previous direction from `state.dir` and still advance one cell.
Never leave the movement delta as `(0, 0)` for a running state.
Advance the head by one cell in the active direction.
When the new head reaches `food`, increment `score`, grow `length` by one, and choose a new food location using `entropy`.
The new food must be inside the board and must not overlap the active snake body or any of the border cells.
Game field is finite, do not wrap around.
Before shifting the snake body, compute the new head x and y from the current head and active direction.
If the new head is outside `0 <= x < state.width` or `0 <= y < state.height`, return a copy of the state with `running = 0` and do not write the out-of-bounds head into `segments`.
If the new head would overlap any active snake body entry from `segments[1]` through `segments[state.length - 1]`, return a copy of the state with `running = 0` and do not write the colliding head into `segments`.

#### Tests

##### keeps moving right when no key is pressed
var straightRightSegments = [87, 86, 85, 84, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
var movedRightSegments = [88, 87, 86, 85, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
var state = { running = 1, width = 20, height = 10, score = 0, length = 4, dir = 1, food = 120, segments = straightRightSegments }
var expected = { running = 1, width = 20, height = 10, score = 0, length = 4, dir = 1, food = 120, segments = movedRightSegments }
expect updateGame(state=state, key=-1, entropy=7) == expected

##### ignores an unrelated key and still advances
var straightRightSegments = [87, 86, 85, 84, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
var movedRightSegments = [88, 87, 86, 85, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
var state = { running = 1, width = 20, height = 10, score = 0, length = 4, dir = 1, food = 120, segments = straightRightSegments }
var expected = { running = 1, width = 20, height = 10, score = 0, length = 4, dir = 1, food = 120, segments = movedRightSegments }
expect updateGame(state=state, key=120, entropy=7) == expected

##### ignores a direct reverse turn
var straightRightSegments = [87, 86, 85, 84, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
var movedRightSegments = [88, 87, 86, 85, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
var state = { running = 1, width = 20, height = 10, score = 0, length = 4, dir = 1, food = 120, segments = straightRightSegments }
var expected = { running = 1, width = 20, height = 10, score = 0, length = 4, dir = 1, food = 120, segments = movedRightSegments }
expect updateGame(state=state, key=97, entropy=7) == expected

##### turns upward on w
var straightRightSegments = [87, 86, 85, 84, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
var movedUpSegments = [67, 87, 86, 85, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
var state = { running = 1, width = 20, height = 10, score = 0, length = 4, dir = 1, food = 120, segments = straightRightSegments }
var expected = { running = 1, width = 20, height = 10, score = 0, length = 4, dir = 0, food = 120, segments = movedUpSegments }
expect updateGame(state=state, key=119, entropy=7) == expected

##### quits immediately on q
var downwardSegments = [87, 67, 47, 27, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
var state = { running = 1, width = 20, height = 10, score = 3, length = 4, dir = 2, food = 55, segments = downwardSegments }
var expected = { running = 0, width = 20, height = 10, score = 3, length = 4, dir = 2, food = 55, segments = downwardSegments }
expect updateGame(state=state, key=113, entropy=99) == expected

##### stops before moving through the bottom wall
var bottomSegments = [187, 167, 147, 127, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
var state = { running = 1, width = 20, height = 10, score = 3, length = 4, dir = 2, food = 55, segments = bottomSegments }
var expected = { running = 0, width = 20, height = 10, score = 3, length = 4, dir = 2, food = 55, segments = bottomSegments }
expect updateGame(state=state, key=-1, entropy=99) == expected

##### stops before moving through the left wall
var leftSegments = [80, 81, 82, 83, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
var state = { running = 1, width = 20, height = 10, score = 3, length = 4, dir = 3, food = 55, segments = leftSegments }
var expected = { running = 0, width = 20, height = 10, score = 3, length = 4, dir = 3, food = 55, segments = leftSegments }
expect updateGame(state=state, key=-1, entropy=99) == expected

##### stops before colliding with the snake body
var loopSegments = [87, 107, 108, 88, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
var state = { running = 1, width = 20, height = 10, score = 3, length = 4, dir = 1, food = 55, segments = loopSegments }
var expected = { running = 0, width = 20, height = 10, score = 3, length = 4, dir = 1, food = 55, segments = loopSegments }
expect updateGame(state=state, key=-1, entropy=99) == expected

### Effect: renderGame(state: SnakeState)
@effects terminal.write
Renders the current snake game state to stdout as an ANSI terminal frame.
Clear the screen and move the cursor to the top-left before drawing.
- Draw a rectangular board with a border
- Walls as `#`
- `state.segments[0]` as `@` (snake head)
- active snake body entries `state.segments[1]` through `state.segments[state.length - 1]` as `o`
- food as `*`
- empty cells as spaces.
- Do not use any other characters.
Before reading or writing any board cell, check that the cell coordinates are inside `0 <= x < state.width` and `0 <= y < state.height`.
Skip any snake segment or food position whose encoded position is outside the board instead of indexing the board.
Display the score and a short controls hint under the board: "Controls: `w`, `a`, `s`, `d` to move and `q` to quit."
If `state.running` is zero, also display a game-over message.

### Flow: Main() -> unit
@effects terminal.write, random, terminal.raw, terminal.read, time.sleep
terminalEnableRaw()
seed = randomInt()
var state = initGame(seed)
renderGame(state)
while isRunning(state):
  key = readKey(80)
  nextSeed = randomInt()
  state := updateGame(state, key, nextSeed)
  renderGame(state)
  sleepMs(70)
terminalRestore()
