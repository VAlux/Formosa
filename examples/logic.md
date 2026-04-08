# Logic

A small program that checks whether a number satisfies several boolean predicates and then
combines them with a logical AND.

---

### isEven(n: int) -> bool

Returns true if n is divisible by 2, false otherwise.

#### Examples
- isEven(n=0) == true
- isEven(n=4) == true
- isEven(n=7) == false

---

### isPositive(n: int) -> bool

Returns true if n is strictly greater than zero, false otherwise.

#### Examples
- isPositive(n=1) == true
- isPositive(n=0) == false
- isPositive(n=-3) == false

---

### and(a: bool, b: bool) -> bool

Returns true only when both a and b are true.

#### Examples
- both(a=true, b=true) == true
- both(a=true, b=false) == false
- both(a=false, b=true) == false
- both(a=false, b=false) == false

---

### Flow: Main(n: int) -> result: bool

Checks whether n is both even and positive.

even   = isEven(n)
pos    = isPositive(n)
result = and(even, pos)
