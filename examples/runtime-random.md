### Builtin: sleepMs(ms: int) -> unit
@effects time.sleep
@provider time
Sleeps for the requested number of milliseconds.

### Builtin: randomInt() -> result: int
@effects random
@provider random
Returns a pseudo-random integer.

### Flow: Main() -> result: int
@effects! random, time.sleep
_ = sleepMs(1)
result = randomInt()
