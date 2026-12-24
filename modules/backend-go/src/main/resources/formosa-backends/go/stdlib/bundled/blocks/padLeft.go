package main

import (
  "strings"
  "unicode/utf8"
)

func padLeft(text string, width int32) string {
  missing := int(width) - utf8.RuneCountInString(text)
  if missing <= 0 {
    return text
  }
  return strings.Repeat(" ", missing) + text
}
