### add(a: int, b: int) -> int
Returns the sum of the two integers.

#### Tests

##### example 1
expect add(a=40, b=2) == 42

---

### timesTwo(x: int) -> int
Returns the input integer multiplied by 2.

#### Tests

##### example 1
expect timesTwo(x=21) == 42

---

### Flow: Main(a: int, b: int) -> y: int
sum = add(a, b)
y   = timesTwo(sum)
