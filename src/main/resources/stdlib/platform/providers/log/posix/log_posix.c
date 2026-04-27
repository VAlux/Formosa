#include <stdio.h>

static void formosa_log(const char *level, const char *message) {
  fprintf(stderr, "[%s] %s\n", level, message == NULL ? "" : message);
}

void logInfo(const char *message) {
  formosa_log("INFO", message);
}

void logWarn(const char *message) {
  formosa_log("WARN", message);
}

void logError(const char *message) {
  formosa_log("ERROR", message);
}
