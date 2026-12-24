package main

func longToInt(value int64) int32 {
  if value > 2147483647 {
    return 2147483647
  }
  if value < -2147483648 {
    return -2147483648
  }
  return int32(value)
}
