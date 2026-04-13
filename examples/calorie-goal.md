# Calorie Goal Calculator

A health and fitness program that estimates daily calorie needs and produces a
weight-loss target by chaining two sub-flows.

**BMR** estimates basal metabolic rate from weight and height using a simplified
Mifflin-St Jeor equation. **TDEE** scales that value by an activity multiplier to
get total daily energy expenditure. **Main** feeds the BMR output directly into TDEE,
then subtracts a calorie deficit to produce the daily calorie goal.

```
weight, height ──► BMR ──► TDEE ──► subtract ──► calorieGoal
                              ▲             ▲
                    activityFactor       deficit
```

---

### scaledWeight(weight: float) -> float
Multiplies weight in kilograms by 10.0, as required by the Mifflin-St Jeor formula.

#### Tests

##### example 1
expect scaledWeight(weight=40.0) == 400.0

##### example 2
expect scaledWeight(weight=60.0) == 600.0

### scaledHeight(height: float) -> float
Multiplies height in centimetres by 6.25, as required by the Mifflin-St Jeor formula.

#### Tests

##### example 1
expect scaledHeight(height=160.0) == 1000.0

##### example 2
expect scaledHeight(height=80.0) == 500.0

### combineBMR(sw: float, sh: float) -> float
Combines the scaled weight and scaled height terms into a BMR estimate.
Subtracts 161.0 — the constant offset from the simplified female Mifflin-St Jeor equation.

#### Tests

##### example 1
expect combineBMR(sw=400.0, sh=1000.0) == 1239.0

##### example 2
expect combineBMR(sw=600.0, sh=500.0) == 939.0

### multiply(a: float, b: float) -> float
Returns the product of a and b.

#### Tests

##### example 1
expect multiply(a=1239.0, b=1.5) == 1858.5

##### example 2
expect multiply(a=2.0, b=3.0) == 6.0

### subtract(a: float, b: float) -> float
Returns a minus b.

#### Tests

##### example 1
expect subtract(a=1858.5, b=500.0) == 1358.5

##### example 2
expect subtract(a=1000.0, b=250.0) == 750.0

---

### Flow: BMR(weight: float, height: float) -> bmr: float
sw  = scaledWeight(weight)
sh  = scaledHeight(height)
bmr = combineBMR(sw, sh)

### Flow: TDEE(bmr: float, activityFactor: float) -> tdee: float
tdee = multiply(bmr, activityFactor)

### Flow: Main(weight: float, height: float, activityFactor: float, deficit: float) -> calorieGoal: float
bmr         = BMR(weight, height)
tdee        = TDEE(bmr, activityFactor)
calorieGoal = subtract(tdee, deficit)
