#include <arpa/inet.h>
#include <netinet/in.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

#define FORMOSA_HTTP_MAX_CONNECTIONS 64
#define FORMOSA_HTTP_REQUEST_BUFFER 8192
#define FORMOSA_HTTP_METHOD_BUFFER 16
#define FORMOSA_HTTP_PATH_BUFFER 1024

typedef struct {
  int fd;
  int parsed;
  char method[FORMOSA_HTTP_METHOD_BUFFER];
  char path[FORMOSA_HTTP_PATH_BUFFER];
} formosa_http_connection_state;

static formosa_http_connection_state formosa_http_connections[FORMOSA_HTTP_MAX_CONNECTIONS];
static const char *FORMOSA_HTTP_EMPTY = "";

static formosa_http_connection_state *formosa_http_find_connection(int fd) {
  for (int i = 0; i < FORMOSA_HTTP_MAX_CONNECTIONS; ++i) {
    if (formosa_http_connections[i].fd == fd) {
      return &formosa_http_connections[i];
    }
  }
  return NULL;
}

static formosa_http_connection_state *formosa_http_ensure_connection(int fd) {
  formosa_http_connection_state *existing = formosa_http_find_connection(fd);
  if (existing != NULL) {
    return existing;
  }

  for (int i = 0; i < FORMOSA_HTTP_MAX_CONNECTIONS; ++i) {
    if (formosa_http_connections[i].fd == 0) {
      formosa_http_connections[i].fd = fd;
      formosa_http_connections[i].parsed = 0;
      formosa_http_connections[i].method[0] = '\0';
      formosa_http_connections[i].path[0] = '\0';
      return &formosa_http_connections[i];
    }
  }

  return NULL;
}

static void formosa_http_release_connection(int fd) {
  formosa_http_connection_state *state = formosa_http_find_connection(fd);
  if (state == NULL) {
    return;
  }

  state->fd = 0;
  state->parsed = 0;
  state->method[0] = '\0';
  state->path[0] = '\0';
}

static void formosa_http_copy_token(char *dest, size_t dest_size, const char *start, size_t len) {
  if (dest == NULL || dest_size == 0) {
    return;
  }

  size_t copy_len = len;
  if (copy_len >= dest_size) {
    copy_len = dest_size - 1;
  }
  if (copy_len > 0) {
    memcpy(dest, start, copy_len);
  }
  dest[copy_len] = '\0';
}

static void formosa_http_parse_request_line(formosa_http_connection_state *state, const char *request) {
  if (state == NULL || request == NULL) {
    return;
  }

  const char *line_end = strstr(request, "\r\n");
  if (line_end == NULL) {
    line_end = strchr(request, '\n');
  }
  if (line_end == NULL) {
    line_end = request + strlen(request);
  }

  const char *first_space = strchr(request, ' ');
  if (first_space == NULL || first_space >= line_end) {
    return;
  }

  const char *second_space = strchr(first_space + 1, ' ');
  if (second_space == NULL || second_space >= line_end) {
    return;
  }

  formosa_http_copy_token(state->method, sizeof(state->method), request, (size_t)(first_space - request));
  formosa_http_copy_token(state->path, sizeof(state->path), first_space + 1, (size_t)(second_space - first_space - 1));
}

static void formosa_http_parse_if_needed(int fd) {
  formosa_http_connection_state *state = formosa_http_ensure_connection(fd);
  if (state == NULL || state->parsed) {
    return;
  }

  char request[FORMOSA_HTTP_REQUEST_BUFFER];
  size_t used = 0;
  request[0] = '\0';

  while (used + 1 < sizeof(request)) {
    ssize_t read_count = recv(fd, request + used, sizeof(request) - used - 1, 0);
    if (read_count <= 0) {
      break;
    }

    used += (size_t)read_count;
    request[used] = '\0';

    if (strstr(request, "\r\n\r\n") != NULL || strstr(request, "\n\n") != NULL) {
      break;
    }
  }

  formosa_http_parse_request_line(state, request);
  state->parsed = 1;
}

static int formosa_http_send_all(int fd, const char *data, size_t length) {
  size_t sent = 0;
  while (sent < length) {
    ssize_t wrote = send(fd, data + sent, length - sent, 0);
    if (wrote <= 0) {
      return -1;
    }
    sent += (size_t)wrote;
  }
  return 0;
}

static const char *formosa_http_reason_phrase(int status) {
  switch (status) {
    case 200:
      return "OK";
    case 404:
      return "Not Found";
    case 405:
      return "Method Not Allowed";
    default:
      return "OK";
  }
}

int httpListen(int port) {
  int server_fd = socket(AF_INET, SOCK_STREAM, 0);
  if (server_fd < 0) {
    return -1;
  }

  int yes = 1;
  setsockopt(server_fd, SOL_SOCKET, SO_REUSEADDR, &yes, sizeof(yes));

  struct sockaddr_in addr;
  memset(&addr, 0, sizeof(addr));
  addr.sin_family = AF_INET;
  addr.sin_addr.s_addr = htonl(INADDR_ANY);
  addr.sin_port = htons((uint16_t)port);

  if (bind(server_fd, (struct sockaddr *)&addr, sizeof(addr)) != 0) {
    close(server_fd);
    return -1;
  }

  if (listen(server_fd, 16) != 0) {
    close(server_fd);
    return -1;
  }

  return server_fd;
}

int httpAccept(int server) {
  int conn_fd = accept(server, NULL, NULL);
  if (conn_fd < 0) {
    return -1;
  }

  formosa_http_connection_state *state = formosa_http_ensure_connection(conn_fd);
  if (state == NULL) {
    close(conn_fd);
    return -1;
  }

  return conn_fd;
}

const char *httpMethod(int conn) {
  formosa_http_parse_if_needed(conn);
  formosa_http_connection_state *state = formosa_http_find_connection(conn);
  if (state == NULL || state->method[0] == '\0') {
    return FORMOSA_HTTP_EMPTY;
  }
  return state->method;
}

const char *httpPath(int conn) {
  formosa_http_parse_if_needed(conn);
  formosa_http_connection_state *state = formosa_http_find_connection(conn);
  if (state == NULL || state->path[0] == '\0') {
    return FORMOSA_HTTP_EMPTY;
  }
  return state->path;
}

void httpSend(int conn, int status, const char *contentType, const char *body) {
  const char *safe_content_type = contentType == NULL ? "text/plain; charset=utf-8" : contentType;
  const char *safe_body = body == NULL ? "" : body;
  const char *reason = formosa_http_reason_phrase(status);
  size_t body_length = strlen(safe_body);

  char header[2048];
  int header_len = snprintf(
      header,
      sizeof(header),
      "HTTP/1.1 %d %s\r\n"
      "Content-Type: %s\r\n"
      "Content-Length: %zu\r\n"
      "Connection: close\r\n"
      "\r\n",
      status,
      reason,
      safe_content_type,
      body_length);

  if (header_len < 0) {
    return;
  }

  size_t bounded_header_len = (size_t)header_len;
  if (bounded_header_len > sizeof(header)) {
    bounded_header_len = sizeof(header);
  }

  if (formosa_http_send_all(conn, header, bounded_header_len) != 0) {
    return;
  }
  if (body_length > 0) {
    formosa_http_send_all(conn, safe_body, body_length);
  }
}

void httpClose(int conn) {
  if (conn < 0) {
    return;
  }

  close(conn);
  formosa_http_release_connection(conn);
}
