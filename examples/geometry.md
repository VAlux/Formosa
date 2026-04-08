## Struct: Vec2

- x: double
- y: double

---

### makeVec2(x: double, y: double) -> Vec2

Constructs a Vec2 from two component doubles.

#### Examples
- makeVec2(x=1.0, y=2.0) == {"x": 1.0, "y": 2.0}
- makeVec2(x=0.0, y=0.0) == {"x": 0.0, "y": 0.0}

### scaleVec2(v: Vec2, factor: double) -> Vec2

Multiplies both components of a Vec2 by a scalar factor.

#### Examples
- scaleVec2(v={"x": 2.0, "y": 3.0}, factor=2.0) == {"x": 4.0, "y": 6.0}
- scaleVec2(v={"x": 1.0, "y": 0.0}, factor=5.0) == {"x": 5.0, "y": 0.0}

### lengthVec2(v: Vec2) -> double

Returns the Euclidean length of a Vec2: sqrt(x*x + y*y).

#### Examples
- lengthVec2(v={"x": 3.0, "y": 4.0}) == 5.0
- lengthVec2(v={"x": 0.0, "y": 0.0}) == 0.0

---

### Flow: Main(x: double, y: double, scale: double) -> len: double

- v = makeVec2(x, y)
- s = scaleVec2(v, scale)
- len = lengthVec2(s)
