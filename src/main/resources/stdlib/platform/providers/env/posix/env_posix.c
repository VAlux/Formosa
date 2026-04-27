#include "types.h"

#include <stdbool.h>
#include <stdlib.h>
#include <string.h>

static const char *FORMOSA_ENV_EMPTY = "";

EnvGetResult envGet(const char *name) {
  EnvGetResult result;
  const char *value = getenv(name);
  if (value == NULL) {
    result.found = false;
    result.value = FORMOSA_ENV_EMPTY;
    return result;
  }

  result.found = true;
  result.value = value;
  return result;
}

bool envHas(const char *name) {
  return getenv(name) != NULL;
}

bool envSet(const char *name, const char *value) {
  return setenv(name, value, 1) == 0;
}

bool envUnset(const char *name) {
  return unsetenv(name) == 0;
}
