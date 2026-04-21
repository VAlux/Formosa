#include <stdint.h>
#include <string.h>

bool neqString(const char* left, const char* right) {
  return strcmp(left, right) != 0;
}
