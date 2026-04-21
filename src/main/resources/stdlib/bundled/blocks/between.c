#include <stdint.h>

bool between(int32_t value, int32_t lower, int32_t upper) {
  int32_t effectiveLower = lower <= upper ? lower : upper;
  int32_t effectiveUpper = lower <= upper ? upper : lower;
  return effectiveLower <= value && value <= effectiveUpper;
}
