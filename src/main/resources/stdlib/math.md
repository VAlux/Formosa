### inc(x: int) -> result: int
Returns `x + 1`.

#### Tests

##### zero
expect inc(0) == 1

##### positive
expect inc(4) == 5

##### negative
expect inc(-3) == -2

### Flow: twiceInc(x: int) -> result: int
first = inc(x)
result = inc(first)
