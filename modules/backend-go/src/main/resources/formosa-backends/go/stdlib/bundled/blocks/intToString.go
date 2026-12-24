package main

import "strconv"

func intToString(value int32) string {
  return strconv.FormatInt(int64(value), 10)
}
