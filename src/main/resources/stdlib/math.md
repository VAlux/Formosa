### inc(x: int) -> result: int
Returns `x + 1`.

#### Examples
- inc(x=0) == 1
- inc(x=4) == 5
- inc(x=-3) == -2

### Flow: twiceInc(x: int) -> result: int
first = inc(x)
result = inc(first)
