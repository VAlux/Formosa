package main

import "strings"

func lineCount(text string) int32 {
  if text == "" {
    return 0
  }
  return int32(strings.Count(strings.TrimSuffix(text, "\n"), "\n") + 1)
}
