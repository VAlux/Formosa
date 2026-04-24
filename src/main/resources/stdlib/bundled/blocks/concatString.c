#include <stdint.h>
#include <stdlib.h>
#include <string.h>

const char* concatString(const char* left, const char* right) {
  static char* buffer = NULL;

  const char* safeLeft = left == NULL ? "" : left;
  const char* safeRight = right == NULL ? "" : right;

  size_t leftLen = strlen(safeLeft);
  size_t rightLen = strlen(safeRight);

  if (leftLen > SIZE_MAX - rightLen - 1) return "";

  size_t required = leftLen + rightLen + 1;
  char* next = malloc(required);
  if (next == NULL) return "";

  memcpy(next, safeLeft, leftLen);
  memcpy(next + leftLen, safeRight, rightLen + 1);

  free(buffer);
  buffer = next;
  return buffer;
}
