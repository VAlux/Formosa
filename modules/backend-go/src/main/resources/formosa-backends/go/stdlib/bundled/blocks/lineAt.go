package main

import "strings"

func lineAt(text string, index int32) string {
  lines := strings.Split(strings.TrimSuffix(text, "\n"), "\n")
  if index < 0 || int(index) >= len(lines) {
    return ""
  }
  return strings.TrimSuffix(lines[index], "\r")
}
