#include <stdint.h>
#include <string.h>

bool eqString(const char* left, const char* right) {
  return strcmp(left, right) == 0;
}
