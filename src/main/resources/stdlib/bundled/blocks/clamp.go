package main

func clamp(value int32, lower int32, upper int32) int32 {
  lo := lower
  hi := upper
  if hi < lo {
    lo, hi = hi, lo
  }
  if value < lo {
    return lo
  }
  if value > hi {
    return hi
  }
  return value
}
