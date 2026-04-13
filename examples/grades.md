@import lib/math_utils.md
@import lib/grading.md

# Course Grade Calculator

Computes a weighted final grade from three components and returns the letter grade.

Weights used: homework 20%, midterm 30%, final exam 50%.

Arithmetic primitives (`sumThree`) come from `lib/math_utils.md`.
Grade conversion (`clampScore`, `letterGrade`) comes from `lib/grading.md`.

---

### hwWeighted(score: double) -> double
Returns 20% of score — the homework contribution to the final grade.

#### Tests

##### example 1
expect hwWeighted(score=100.0) == 20.0

##### example 2
expect hwWeighted(score=80.0) == 16.0

##### example 3
expect hwWeighted(score=0.0) == 0.0

### midWeighted(score: double) -> double
Returns 30% of score — the midterm contribution to the final grade.

#### Tests

##### example 1
expect midWeighted(score=100.0) == 30.0

##### example 2
expect midWeighted(score=70.0) == 21.0

##### example 3
expect midWeighted(score=0.0) == 0.0

### finWeighted(score: double) -> double
Returns 50% of score — the final exam contribution to the final grade.

#### Tests

##### example 1
expect finWeighted(score=100.0) == 50.0

##### example 2
expect finWeighted(score=90.0) == 45.0

##### example 3
expect finWeighted(score=0.0) == 0.0

---

### Flow: Main(homework: double, midterm: double, final: double) -> grade: string

Applies per-component weights, sums them into a total score (clamped to 0–100),
and converts to a letter grade.

hw_pts  = hwWeighted(homework)
mid_pts = midWeighted(midterm)
fin_pts = finWeighted(final)
total   = sumThree(hw_pts, mid_pts, fin_pts)
clamped = clampScore(total)
grade   = letterGrade(clamped)
