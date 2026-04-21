#include <stdint.h>

int32_t formosa_div(int32_t numerator, int32_t denominator) {
  if (denominator == 0) {
    return 0;
  }
  return numerator / denominator;
}
