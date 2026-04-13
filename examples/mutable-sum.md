### lt(a: int, b: int) -> bool
Returns true if `a` is less than `b`.

#### Tests

##### less than
expect lt(1, 2) == true

##### equal
expect lt(2, 2) == false

### add(a: int, b: int) -> int
Returns the sum of `a` and `b`.

#### Tests

##### sums values
expect add(1, 2) == 3

### Flow: Main(n: int) -> result: int
var i = 0
var acc = 0
while lt(i, n):
  acc := add(acc, i)
  i := add(i, 1)
result = acc
