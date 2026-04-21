#include <stdint.h>

int32_t formosa_abs(int32_t value) {
  return value < 0 ? -value : value;
}
