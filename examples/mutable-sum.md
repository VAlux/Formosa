### lt(a: int, b: int) -> bool
Returns true if `a` is less than `b`.

#### Examples
- lt(a=1, b=2) == true
- lt(a=2, b=2) == false

### add(a: int, b: int) -> int
Returns the sum of `a` and `b`.

#### Examples
- add(a=1, b=2) == 3

### Flow: Main(n: int) -> result: int
var i = 0
var acc = 0
while lt(i, n):
  acc := add(acc, i)
  i := add(i, 1)
result = acc
