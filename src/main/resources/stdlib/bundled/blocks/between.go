package main

func between(value int32, lower int32, upper int32) bool {
  lo := lower
  hi := upper
  if hi < lo {
    lo, hi = hi, lo
  }
  return value >= lo && value <= hi
}
