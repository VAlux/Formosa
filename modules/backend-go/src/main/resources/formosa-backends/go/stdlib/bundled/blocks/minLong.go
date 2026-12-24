package main

func minLong(left int64, right int64) int64 {
  if left < right {
    return left
  }
  return right
}
