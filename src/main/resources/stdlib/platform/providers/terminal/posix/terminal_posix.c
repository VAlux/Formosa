#include <stdio.h>
#include <sys/select.h>
#include <termios.h>
#include <unistd.h>

static struct termios formosa_terminal_original;
static int formosa_terminal_raw_enabled = 0;

void printLine(const char* line) {
  const char* safeLine = line == NULL ? "" : line;
  if (fputs(safeLine, stdout) == EOF) {
    return;
  }
  if (fputc('\n', stdout) == EOF) {
    return;
  }
  fflush(stdout);
}

void terminalEnableRaw(void) {
  if (formosa_terminal_raw_enabled) {
    return;
  }

  struct termios raw;
  if (tcgetattr(STDIN_FILENO, &formosa_terminal_original) != 0) {
    return;
  }
  raw = formosa_terminal_original;
  raw.c_lflag &= (tcflag_t)~(ICANON | ECHO);
  raw.c_cc[VMIN] = 0;
  raw.c_cc[VTIME] = 0;
  if (tcsetattr(STDIN_FILENO, TCSANOW, &raw) == 0) {
    formosa_terminal_raw_enabled = 1;
  }
}

void terminalRestore(void) {
  if (!formosa_terminal_raw_enabled) {
    return;
  }
  if (tcsetattr(STDIN_FILENO, TCSANOW, &formosa_terminal_original) == 0) {
    formosa_terminal_raw_enabled = 0;
  }
}

int readKey(int timeoutMs) {
  fd_set readfds;
  FD_ZERO(&readfds);
  FD_SET(STDIN_FILENO, &readfds);

  struct timeval timeout;
  timeout.tv_sec = timeoutMs > 0 ? timeoutMs / 1000 : 0;
  timeout.tv_usec = timeoutMs > 0 ? (timeoutMs % 1000) * 1000 : 0;

  int ready = select(STDIN_FILENO + 1, &readfds, 0, 0, &timeout);
  if (ready <= 0) {
    return -1;
  }

  unsigned char ch = 0;
  if (read(STDIN_FILENO, &ch, 1) != 1) {
    return -1;
  }
  return (int)ch;
}
