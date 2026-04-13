# Logic

A small program that checks whether a number satisfies several boolean predicates and then
combines them with a logical AND.

---

### isEven(n: int) -> bool

Returns true if n is divisible by 2, false otherwise.

#### Tests

##### example 1
expect isEven(n=0) == true

##### example 2
expect isEven(n=4) == true

##### example 3
expect isEven(n=7) == false

---

### isPositive(n: int) -> bool

Returns true if n is strictly greater than zero, false otherwise.

#### Tests

##### example 1
expect isPositive(n=1) == true

##### example 2
expect isPositive(n=0) == false

##### example 3
expect isPositive(n=-3) == false

### Flow: Main(n: int) -> result: bool

Checks whether n is both even and positive.

even   = isEven(n)
pos    = isPositive(n)
result = even and pos
