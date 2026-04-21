#include <stdint.h>

int32_t clamp(int32_t value, int32_t lower, int32_t upper) {
  int32_t effectiveLower = lower <= upper ? lower : upper;
  int32_t effectiveUpper = lower <= upper ? upper : lower;
  if (value < effectiveLower) {
    return effectiveLower;
  }
  if (value > effectiveUpper) {
    return effectiveUpper;
  }
  return value;
}
