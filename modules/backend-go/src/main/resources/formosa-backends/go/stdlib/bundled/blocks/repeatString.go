package main

import "strings"

func repeatString(text string, count int32) string {
  if count <= 0 {
    return ""
  }
  return strings.Repeat(text, int(count))
}
