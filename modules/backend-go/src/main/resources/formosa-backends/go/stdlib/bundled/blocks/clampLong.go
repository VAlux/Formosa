package main

func clampLong(value int64, lower int64, upper int64) int64 {
  if upper < lower {
    lower, upper = upper, lower
  }
  if value < lower {
    return lower
  }
  if value > upper {
    return upper
  }
  return value
}
