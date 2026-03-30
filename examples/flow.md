### add(a: int, b: int) -> int

Returns the sum of the two integers.

- add(a=40, b=2) == 42

---

### timesTwo(x: int) -> int

Returns the input integer multiplied by 2.

- timesTwo(x=21) == 42

---

### Flow: Main(a: int, b: int) -> (y: int)
- IN.a -> add.a
- IN.b -> add.b
- add.add -> timesTwo.x
- timesTwo.y -> OUT.y
