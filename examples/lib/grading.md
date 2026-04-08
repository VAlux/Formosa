# Grading Utilities

Helpers for converting numeric scores to letter grades.

### clampScore(score: double) -> double
Clamps a score to the range [0.0, 100.0]. Values above 100 become 100, below 0 become 0.

#### Examples
- clampScore(score=105.0) == 100.0
- clampScore(score=-5.0) == 0.0
- clampScore(score=78.5) == 78.5

### letterGrade(score: double) -> string
Returns a letter grade for a numeric score: "A" for >= 90, "B" for >= 80, "C" for >= 70,
"D" for >= 60, and "F" otherwise.

#### Examples
- letterGrade(score=92.0) == "A"
- letterGrade(score=85.0) == "B"
- letterGrade(score=73.0) == "C"
- letterGrade(score=61.0) == "D"
- letterGrade(score=50.0) == "F"
