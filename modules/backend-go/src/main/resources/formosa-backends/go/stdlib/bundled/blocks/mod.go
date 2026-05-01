package main

func mod(dividend int32, divisor int32) int32 {
  if divisor == 0 {
    return 0
  }
  return dividend % divisor
}
