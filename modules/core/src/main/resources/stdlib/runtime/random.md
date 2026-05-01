# Runtime Random

Host-backed randomness capabilities.

### Builtin: randomInt() -> result: int
@effects random
Returns a pseudo-random integer.

### Builtin: randomIntBetween(lower: int, upper: int) -> result: int
@effects random
Returns a pseudo-random integer in the inclusive range defined by `lower` and `upper`.
If the bounds are reversed, the smaller bound is used as the lower limit and the larger bound as the upper limit.
