#include "types.h"

#include <errno.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/wait.h>

static const char *FORMOSA_PROCESS_EMPTY = "";

static ProcessRunResult formosa_process_error(int code, const char *message) {
  ProcessRunResult result;
  result.ok = false;
  result.code = code;
  result.out = FORMOSA_PROCESS_EMPTY;
  result.err = message == NULL ? FORMOSA_PROCESS_EMPTY : message;
  return result;
}

ProcessRunResult processRun(const char *command) {
  FILE *pipe = popen(command, "r");
  if (pipe == NULL) {
    return formosa_process_error(errno, "failed to start process");
  }

  size_t capacity = 4096;
  size_t length = 0;
  char *buffer = (char *)malloc(capacity);
  if (buffer == NULL) {
    pclose(pipe);
    return formosa_process_error(ENOMEM, "failed to allocate process output buffer");
  }
  buffer[0] = '\0';

  char chunk[1024];
  while (fgets(chunk, sizeof(chunk), pipe) != NULL) {
    size_t chunk_len = strlen(chunk);
    if (length + chunk_len + 1 > capacity) {
      size_t next_capacity = capacity;
      while (length + chunk_len + 1 > next_capacity) {
        next_capacity *= 2;
      }

      char *next = (char *)realloc(buffer, next_capacity);
      if (next == NULL) {
        free(buffer);
        pclose(pipe);
        return formosa_process_error(ENOMEM, "failed to grow process output buffer");
      }
      buffer = next;
      capacity = next_capacity;
    }

    memcpy(buffer + length, chunk, chunk_len);
    length += chunk_len;
    buffer[length] = '\0';
  }

  int status = pclose(pipe);
  int code = status;
  if (status != -1 && WIFEXITED(status)) {
    code = WEXITSTATUS(status);
  }

  ProcessRunResult result;
  result.ok = status != -1 && code == 0;
  result.code = code;
  result.out = buffer;
  result.err = FORMOSA_PROCESS_EMPTY;
  return result;
}
