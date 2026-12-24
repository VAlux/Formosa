package main

import "strconv"

func longToString(value int64) string {
  return strconv.FormatInt(value, 10)
}
