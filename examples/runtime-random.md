@import std/runtime/time.md
@import std/runtime/random.md

### Flow: Main() -> result: int
@effects random, time.sleep
sleepMs(1)
result = randomInt()
