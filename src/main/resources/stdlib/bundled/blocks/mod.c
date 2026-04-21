#include <stdint.h>

int32_t mod(int32_t dividend, int32_t divisor) {
  if (divisor == 0) {
    return 0;
  }
  return dividend % divisor;
}
