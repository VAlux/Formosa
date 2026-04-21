# Essential Integer functionality

### inc(x: int) -> result: int
Returns `x + 1`.

#### Tests

##### zero
expect inc(0) == 1

##### positive
expect inc(4) == 5

##### negative
expect inc(-3) == -2

### dec(x: int) -> result: int
Returns `x - 1`.

#### Tests

##### zero
expect dec(0) == -1

##### positive
expect dec(4) == 3

##### negative
expect dec(-3) == -4

### add(left: int, right: int) -> result: int
Returns the sum of `left` and `right`.

#### Tests

##### positive
expect add(2, 3) == 5

##### mixed
expect add(-2, 5) == 3

##### zero
expect add(0, 0) == 0

### sub(left: int, right: int) -> result: int
Returns `left - right`.

#### Tests

##### positive
expect sub(9, 4) == 5

##### mixed
expect sub(-2, 5) == -7

##### negative rhs
expect sub(6, -3) == 9

### mul(left: int, right: int) -> result: int
Returns the product of `left` and `right`.

#### Tests

##### positive
expect mul(6, 7) == 42

##### mixed
expect mul(-3, 5) == -15

##### zero
expect mul(9, 0) == 0

### div(numerator: int, denominator: int) -> result: int
Returns integer division truncated toward zero. If `denominator` is `0`, returns `0`.

#### Tests

##### positive
expect div(7, 3) == 2

##### negative
expect div(-7, 3) == -2

##### zero denominator
expect div(7, 0) == 0

### mod(dividend: int, divisor: int) -> result: int
Returns the integer remainder using C-style truncating division semantics. If `divisor` is `0`, returns `0`.

#### Tests

##### positive
expect mod(7, 3) == 1

##### negative dividend
expect mod(-7, 3) == -1

##### zero divisor
expect mod(7, 0) == 0

### abs(value: int) -> result: int
Returns the absolute value of `value`.

#### Tests

##### positive
expect abs(9) == 9

##### negative
expect abs(-9) == 9

##### zero
expect abs(0) == 0

### min(left: int, right: int) -> result: int
Returns the smaller of `left` and `right`.

#### Tests

##### left smaller
expect min(2, 5) == 2

##### right smaller
expect min(5, 2) == 2

##### equal
expect min(4, 4) == 4

### max(left: int, right: int) -> result: int
Returns the larger of `left` and `right`.

#### Tests

##### left larger
expect max(5, 2) == 5

##### right larger
expect max(2, 5) == 5

##### equal
expect max(4, 4) == 4

### clamp(value: int, lower: int, upper: int) -> result: int
Clamps `value` into the inclusive range defined by `lower` and `upper`. If the bounds are reversed, the smaller bound is used as the lower limit and the larger bound as the upper limit.

#### Tests

##### inside range
expect clamp(7, 0, 10) == 7

##### below range
expect clamp(-2, 0, 10) == 0

##### above range
expect clamp(22, 0, 10) == 10

##### reversed bounds
expect clamp(22, 10, 0) == 10

### eq(left: int, right: int) -> result: bool
Returns `true` when `left` and `right` are equal.

#### Tests

##### equal
expect eq(4, 4)

##### different
expect eq(4, 5) == false

### neq(left: int, right: int) -> result: bool
Returns `true` when `left` and `right` are not equal.

#### Tests

##### different
expect neq(4, 5)

##### equal
expect neq(4, 4) == false

### lt(left: int, right: int) -> result: bool
Returns `true` when `left` is less than `right`.

#### Tests

##### true
expect lt(2, 5)

##### false
expect lt(5, 2) == false

##### equal
expect lt(5, 5) == false

### lte(left: int, right: int) -> result: bool
Returns `true` when `left` is less than or equal to `right`.

#### Tests

##### less
expect lte(2, 5)

##### equal
expect lte(5, 5)

##### greater
expect lte(6, 5) == false

### gt(left: int, right: int) -> result: bool
Returns `true` when `left` is greater than `right`.

#### Tests

##### true
expect gt(5, 2)

##### false
expect gt(2, 5) == false

##### equal
expect gt(5, 5) == false

### gte(left: int, right: int) -> result: bool
Returns `true` when `left` is greater than or equal to `right`.

#### Tests

##### greater
expect gte(6, 5)

##### equal
expect gte(5, 5)

##### less
expect gte(2, 5) == false

### between(value: int, lower: int, upper: int) -> result: bool
Returns `true` when `value` lies inside the inclusive range defined by `lower` and `upper`. Reversed bounds are normalized the same way as `clamp`.

#### Tests

##### inside range
expect between(5, 0, 10)

##### outside range
expect between(12, 0, 10) == false

##### on boundary
expect between(10, 0, 10)

##### reversed bounds
expect between(5, 10, 0)
