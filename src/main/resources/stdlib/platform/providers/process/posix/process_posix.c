#include "types.h"

#include <errno.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/select.h>
#include <sys/wait.h>
#include <unistd.h>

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

static int formosa_process_append(char **buffer, size_t *length, size_t *capacity, const char *data, size_t data_len) {
  if (*buffer == NULL) {
    *capacity = 4096;
    *length = 0;
    *buffer = (char *)malloc(*capacity);
    if (*buffer == NULL) {
      return -1;
    }
    (*buffer)[0] = '\0';
  }

  if (*length + data_len + 1 > *capacity) {
    size_t next_capacity = *capacity;
    while (*length + data_len + 1 > next_capacity) {
      next_capacity *= 2;
    }
    char *next = (char *)realloc(*buffer, next_capacity);
    if (next == NULL) {
      return -1;
    }
    *buffer = next;
    *capacity = next_capacity;
  }

  if (data_len > 0) {
    memcpy(*buffer + *length, data, data_len);
    *length += data_len;
  }
  (*buffer)[*length] = '\0';
  return 0;
}

static void formosa_process_read_available(int fd, char **buffer, size_t *length, size_t *capacity, bool *open) {
  char chunk[1024];
  ssize_t count = read(fd, chunk, sizeof(chunk));
  if (count > 0) {
    if (formosa_process_append(buffer, length, capacity, chunk, (size_t)count) != 0) {
      *open = false;
      close(fd);
    }
    return;
  }
  if (count == 0 || (count < 0 && errno != EINTR)) {
    *open = false;
    close(fd);
  }
}

ProcessRunResult processRunCapture(const char *command) {
  int stdout_pipe[2];
  int stderr_pipe[2];
  if (pipe(stdout_pipe) != 0) {
    return formosa_process_error(errno, "failed to create stdout pipe");
  }
  if (pipe(stderr_pipe) != 0) {
    int code = errno;
    close(stdout_pipe[0]);
    close(stdout_pipe[1]);
    return formosa_process_error(code, "failed to create stderr pipe");
  }

  pid_t pid = fork();
  if (pid < 0) {
    int code = errno;
    close(stdout_pipe[0]);
    close(stdout_pipe[1]);
    close(stderr_pipe[0]);
    close(stderr_pipe[1]);
    return formosa_process_error(code, "failed to fork process");
  }

  if (pid == 0) {
    close(stdout_pipe[0]);
    close(stderr_pipe[0]);
    dup2(stdout_pipe[1], STDOUT_FILENO);
    dup2(stderr_pipe[1], STDERR_FILENO);
    close(stdout_pipe[1]);
    close(stderr_pipe[1]);
    execl("/bin/sh", "sh", "-c", command == NULL ? "" : command, (char *)NULL);
    _exit(127);
  }

  close(stdout_pipe[1]);
  close(stderr_pipe[1]);

  char *out = NULL;
  char *err = NULL;
  size_t out_len = 0;
  size_t err_len = 0;
  size_t out_capacity = 0;
  size_t err_capacity = 0;
  bool stdout_open = true;
  bool stderr_open = true;

  while (stdout_open || stderr_open) {
    fd_set readfds;
    FD_ZERO(&readfds);
    int max_fd = -1;
    if (stdout_open) {
      FD_SET(stdout_pipe[0], &readfds);
      max_fd = stdout_pipe[0] > max_fd ? stdout_pipe[0] : max_fd;
    }
    if (stderr_open) {
      FD_SET(stderr_pipe[0], &readfds);
      max_fd = stderr_pipe[0] > max_fd ? stderr_pipe[0] : max_fd;
    }

    if (select(max_fd + 1, &readfds, NULL, NULL, NULL) < 0) {
      if (errno == EINTR) {
        continue;
      }
      break;
    }

    if (stdout_open && FD_ISSET(stdout_pipe[0], &readfds)) {
      formosa_process_read_available(stdout_pipe[0], &out, &out_len, &out_capacity, &stdout_open);
    }
    if (stderr_open && FD_ISSET(stderr_pipe[0], &readfds)) {
      formosa_process_read_available(stderr_pipe[0], &err, &err_len, &err_capacity, &stderr_open);
    }
  }

  int status = 0;
  int wait_status = waitpid(pid, &status, 0);
  int code = status;
  if (wait_status != -1 && WIFEXITED(status)) {
    code = WEXITSTATUS(status);
  }

  if (out == NULL && formosa_process_append(&out, &out_len, &out_capacity, "", 0) != 0) {
    out = (char *)FORMOSA_PROCESS_EMPTY;
  }
  if (err == NULL && formosa_process_append(&err, &err_len, &err_capacity, "", 0) != 0) {
    err = (char *)FORMOSA_PROCESS_EMPTY;
  }

  ProcessRunResult result;
  result.ok = wait_status != -1 && code == 0;
  result.code = wait_status == -1 ? errno : code;
  result.out = out == NULL ? FORMOSA_PROCESS_EMPTY : out;
  result.err = err == NULL ? FORMOSA_PROCESS_EMPTY : err;
  return result;
}

void processExit(int code) {
  exit(code);
}
