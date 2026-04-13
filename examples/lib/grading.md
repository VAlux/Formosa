# Grading Utilities

Helpers for converting numeric scores to letter grades.

### clampScore(score: double) -> double
Clamps a score to the range [0.0, 100.0]. Values above 100 become 100, below 0 become 0.

#### Tests

##### example 1
expect clampScore(score=105.0) == 100.0

##### example 2
expect clampScore(score=-5.0) == 0.0

##### example 3
expect clampScore(score=78.5) == 78.5

### letterGrade(score: double) -> string
Returns a letter grade for a numeric score: "A" for >= 90, "B" for >= 80, "C" for >= 70,
"D" for >= 60, and "F" otherwise.

#### Tests

##### example 1
expect letterGrade(score=92.0) == "A"

##### example 2
expect letterGrade(score=85.0) == "B"

##### example 3
expect letterGrade(score=73.0) == "C"

##### example 4
expect letterGrade(score=61.0) == "D"

##### example 5
expect letterGrade(score=50.0) == "F"
