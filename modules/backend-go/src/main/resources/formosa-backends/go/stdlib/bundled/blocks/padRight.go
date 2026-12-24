package main

import (
  "strings"
  "unicode/utf8"
)

func padRight(text string, width int32) string {
  missing := int(width) - utf8.RuneCountInString(text)
  if missing <= 0 {
    return text
  }
  return text + strings.Repeat(" ", missing)
}
