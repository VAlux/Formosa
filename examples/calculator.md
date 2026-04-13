# Calculator

A calculator that evaluates arithmetic expressions with `+`, `-`, `*`, `/`, and parentheses.

```
expr ──► evalExpr ──► result
```

---

### evalExpr(expr: string) -> float
Evaluates an arithmetic expression string that may contain floating-point literals,
the operators +, -, *, /, and arbitrarily nested parentheses.
Uses a recursive-descent parser with standard precedence (* and / bind tighter than + and -).
Unary minus is supported (e.g. "-(3+2)" or "-4*2").

#### Tests

##### example 1
expect evalExpr(expr="1+2") == 3.0

##### example 2
expect evalExpr(expr="2*3+4") == 10.0

##### example 3
expect evalExpr(expr="2*(3+4)") == 14.0

##### example 4
expect evalExpr(expr="10/(2+3)") == 2.0

##### example 5
expect evalExpr(expr="(1+2)*(3+4)") == 21.0

##### example 6
expect evalExpr(expr="100-4*25") == 0.0

---

### Flow: Main(expr: string) -> result: float
Evaluates the expression string and returns the floating-point result.
- result = evalExpr(expr)
