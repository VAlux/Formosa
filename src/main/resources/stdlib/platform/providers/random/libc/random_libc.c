#include <stdlib.h>
#include <time.h>

static int formosa_random_seeded = 0;

int randomInt(void) {
  if (!formosa_random_seeded) {
    srand((unsigned int)time(0));
    formosa_random_seeded = 1;
  }
  return rand();
}

int randomIntBetween(int lower, int upper) {
  int lo = lower < upper ? lower : upper;
  int hi = lower < upper ? upper : lower;
  unsigned int span = (unsigned int)(hi - lo) + 1u;
  if (span == 0u) {
    return randomInt();
  }
  return lo + (int)((unsigned int)randomInt() % span);
}
