#include <arpa/inet.h>
#include <ctype.h>
#include <netinet/in.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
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
  char request[FORMOSA_HTTP_REQUEST_BUFFER + 1];
  char body[FORMOSA_HTTP_REQUEST_BUFFER + 1];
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
      formosa_http_connections[i].request[0] = '\0';
      formosa_http_connections[i].body[0] = '\0';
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
  state->request[0] = '\0';
  state->body[0] = '\0';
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

static const char *formosa_http_header_end(const char *request) {
  const char *crlf = strstr(request, "\r\n\r\n");
  if (crlf != NULL) {
    return crlf + 4;
  }
  const char *lf = strstr(request, "\n\n");
  if (lf != NULL) {
    return lf + 2;
  }
  return NULL;
}

static int formosa_http_content_length(const char *request) {
  const char *headers_end = formosa_http_header_end(request);
  const char *line = strchr(request, '\n');
  if (line == NULL || headers_end == NULL) {
    return 0;
  }
  line += 1;

  while (line < headers_end && *line != '\0') {
    const char *line_end = strchr(line, '\n');
    if (line_end == NULL || line_end > headers_end) {
      line_end = headers_end;
    }
    const char *colon = memchr(line, ':', (size_t)(line_end - line));
    if (colon != NULL) {
      size_t name_len = (size_t)(colon - line);
      while (name_len > 0 && (line[name_len - 1] == '\r' || isspace((unsigned char)line[name_len - 1]))) {
        name_len -= 1;
      }
      if (name_len == strlen("Content-Length") && strncasecmp(line, "Content-Length", name_len) == 0) {
        const char *value = colon + 1;
        while (value < line_end && isspace((unsigned char)*value)) {
          value += 1;
        }
        return atoi(value);
      }
    }
    line = line_end;
    while (*line == '\n' || *line == '\r') {
      line += 1;
    }
  }

  return 0;
}

static void formosa_http_store_body(formosa_http_connection_state *state, size_t used) {
  const char *body_start = formosa_http_header_end(state->request);
  if (body_start == NULL) {
    state->body[0] = '\0';
    return;
  }

  size_t header_len = (size_t)(body_start - state->request);
  if (header_len > used) {
    state->body[0] = '\0';
    return;
  }

  size_t body_len = used - header_len;
  if (body_len > FORMOSA_HTTP_REQUEST_BUFFER) {
    body_len = FORMOSA_HTTP_REQUEST_BUFFER;
  }
  if (body_len > 0) {
    memcpy(state->body, body_start, body_len);
  }
  state->body[body_len] = '\0';
}

static void formosa_http_parse_if_needed(int fd) {
  formosa_http_connection_state *state = formosa_http_ensure_connection(fd);
  if (state == NULL || state->parsed) {
    return;
  }

  size_t used = 0;
  state->request[0] = '\0';
  int expected_body_len = 0;

  while (used + 1 < sizeof(state->request)) {
    ssize_t read_count = recv(fd, state->request + used, sizeof(state->request) - used - 1, 0);
    if (read_count <= 0) {
      break;
    }

    used += (size_t)read_count;
    state->request[used] = '\0';

    const char *headers_end = formosa_http_header_end(state->request);
    if (headers_end != NULL) {
      if (expected_body_len == 0) {
        expected_body_len = formosa_http_content_length(state->request);
      }
      size_t header_len = (size_t)(headers_end - state->request);
      if (used >= header_len + (size_t)expected_body_len) {
        break;
      }
    }
  }

  formosa_http_parse_request_line(state, state->request);
  formosa_http_store_body(state, used);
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

const char *httpHeader(int conn, const char *name) {
  formosa_http_parse_if_needed(conn);
  formosa_http_connection_state *state = formosa_http_find_connection(conn);
  if (state == NULL || name == NULL || name[0] == '\0') {
    return FORMOSA_HTTP_EMPTY;
  }

  const char *headers_end = formosa_http_header_end(state->request);
  const char *line = strchr(state->request, '\n');
  if (headers_end == NULL || line == NULL) {
    return FORMOSA_HTTP_EMPTY;
  }
  line += 1;

  while (line < headers_end && *line != '\0') {
    const char *line_end = strchr(line, '\n');
    if (line_end == NULL || line_end > headers_end) {
      line_end = headers_end;
    }
    const char *colon = memchr(line, ':', (size_t)(line_end - line));
    if (colon != NULL) {
      size_t header_name_len = (size_t)(colon - line);
      while (header_name_len > 0 &&
             (line[header_name_len - 1] == '\r' || isspace((unsigned char)line[header_name_len - 1]))) {
        header_name_len -= 1;
      }
      if (header_name_len == strlen(name) && strncasecmp(line, name, header_name_len) == 0) {
        const char *value_start = colon + 1;
        while (value_start < line_end && isspace((unsigned char)*value_start)) {
          value_start += 1;
        }
        const char *value_end = line_end;
        while (value_end > value_start && (value_end[-1] == '\r' || value_end[-1] == '\n')) {
          value_end -= 1;
        }
        size_t value_len = (size_t)(value_end - value_start);
        char *value = (char *)malloc(value_len + 1);
        if (value == NULL) {
          return FORMOSA_HTTP_EMPTY;
        }
        memcpy(value, value_start, value_len);
        value[value_len] = '\0';
        return value;
      }
    }
    line = line_end;
    while (*line == '\n' || *line == '\r') {
      line += 1;
    }
  }

  return FORMOSA_HTTP_EMPTY;
}

const char *httpBody(int conn) {
  formosa_http_parse_if_needed(conn);
  formosa_http_connection_state *state = formosa_http_find_connection(conn);
  if (state == NULL || state->body[0] == '\0') {
    return FORMOSA_HTTP_EMPTY;
  }
  return state->body;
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
