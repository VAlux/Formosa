package main

func modLong(left int64, right int64) int64 {
  if right == 0 {
    return 0
  }
  return left % right
}
