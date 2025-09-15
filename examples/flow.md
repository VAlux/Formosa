### Block: AddTwo
- **Inputs:** a i32, b i32
- **Output:** sum i32
- **Description:** Return the sum of the two integers.
- **Example:** [40, 2] => 42

### Block: TimesTwo
- **Inputs:** x i32
- **Output:** y i32
- **Description:** Return the input integer multiplied by 2.
- **Example:** 21 => 42

### Flow: Main
- **Inputs:** a i32, b i32
- **Outputs:** y i32
- **Wires:**
    - IN.a -> AddTwo.a
    - IN.b -> AddTwo.b
    - AddTwo.sum -> TimesTwo.x
    - TimesTwo.y -> OUT.y
    