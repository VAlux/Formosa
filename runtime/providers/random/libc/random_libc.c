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
