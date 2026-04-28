#include "types.h"

#include <errno.h>
#include <fcntl.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <unistd.h>

static const char *FORMOSA_FS_EMPTY = "";

static formosa_bytes formosa_fs_empty_bytes(void) {
  formosa_bytes value;
  value.len = 0;
  value.data = NULL;
  return value;
}

static FsStatResult formosa_fs_stat_error(int code) {
  FsStatResult result;
  result.ok = false;
  result.code = code;
  result.exists = false;
  result.isFile = false;
  result.isDir = false;
  result.size = 0;
  return result;
}

static FsReadTextResult formosa_fs_read_text_error(int code) {
  FsReadTextResult result;
  result.ok = false;
  result.code = code;
  result.content = FORMOSA_FS_EMPTY;
  return result;
}

static FsReadBytesResult formosa_fs_read_bytes_error(int code) {
  FsReadBytesResult result;
  result.ok = false;
  result.code = code;
  result.content = formosa_fs_empty_bytes();
  return result;
}

static FsWriteResult formosa_fs_write_error(int code) {
  FsWriteResult result;
  result.ok = false;
  result.code = code;
  result.bytesWritten = 0;
  return result;
}

static FsOpResult formosa_fs_op_result(bool ok, int code) {
  FsOpResult result;
  result.ok = ok;
  result.code = code;
  return result;
}

static FsPathResult formosa_fs_path_result(bool ok, int code, const char *path) {
  FsPathResult result;
  result.ok = ok;
  result.code = code;
  result.path = path == NULL ? FORMOSA_FS_EMPTY : path;
  return result;
}

static bool formosa_fs_is_valid_utf8(const uint8_t *data, int64_t len) {
  int64_t i = 0;
  while (i < len) {
    uint8_t byte = data[i];
    if (byte <= 0x7F) {
      i += 1;
      continue;
    }

    int extra = 0;
    uint32_t codepoint = 0;
    if ((byte & 0xE0u) == 0xC0u) {
      extra = 1;
      codepoint = (uint32_t)(byte & 0x1Fu);
      if (codepoint < 0x02u) {
        return false;
      }
    } else if ((byte & 0xF0u) == 0xE0u) {
      extra = 2;
      codepoint = (uint32_t)(byte & 0x0Fu);
    } else if ((byte & 0xF8u) == 0xF0u) {
      extra = 3;
      codepoint = (uint32_t)(byte & 0x07u);
      if (codepoint > 0x04u) {
        return false;
      }
    } else {
      return false;
    }

    if (i + extra >= len) {
      return false;
    }

    for (int j = 1; j <= extra; ++j) {
      uint8_t continuation = data[i + j];
      if ((continuation & 0xC0u) != 0x80u) {
        return false;
      }
      codepoint = (codepoint << 6) | (uint32_t)(continuation & 0x3Fu);
    }

    if ((extra == 1 && codepoint < 0x80u) ||
        (extra == 2 && codepoint < 0x800u) ||
        (extra == 3 && codepoint < 0x10000u) ||
        codepoint > 0x10FFFFu ||
        (codepoint >= 0xD800u && codepoint <= 0xDFFFu)) {
      return false;
    }

    i += (int64_t)extra + 1;
  }

  return true;
}

static FsReadBytesResult formosa_fs_read_raw(const char *path) {
  int fd = open(path, O_RDONLY);
  if (fd < 0) {
    return formosa_fs_read_bytes_error(errno);
  }

  struct stat st;
  if (fstat(fd, &st) != 0) {
    int code = errno;
    close(fd);
    return formosa_fs_read_bytes_error(code);
  }

  if (!S_ISREG(st.st_mode)) {
    close(fd);
    return formosa_fs_read_bytes_error(EISDIR);
  }

  int64_t size = (int64_t)st.st_size;
  uint8_t *buffer = NULL;
  if (size > 0) {
    buffer = (uint8_t *)malloc((size_t)size);
    if (buffer == NULL) {
      close(fd);
      return formosa_fs_read_bytes_error(ENOMEM);
    }
  }

  int64_t offset = 0;
  while (offset < size) {
    ssize_t count = read(fd, buffer + offset, (size_t)(size - offset));
    if (count < 0) {
      if (errno == EINTR) {
        continue;
      }
      int code = errno;
      close(fd);
      free(buffer);
      return formosa_fs_read_bytes_error(code);
    }
    if (count == 0) {
      break;
    }
    offset += (int64_t)count;
  }

  close(fd);

  FsReadBytesResult result;
  result.ok = true;
  result.code = 0;
  result.content.len = offset;
  result.content.data = buffer;
  return result;
}

static FsWriteResult formosa_fs_write_raw(const char *path, const uint8_t *data, int64_t len, int flags) {
  int fd = open(path, O_WRONLY | O_CREAT | flags, 0666);
  if (fd < 0) {
    return formosa_fs_write_error(errno);
  }

  int64_t offset = 0;
  while (offset < len) {
    ssize_t count = write(fd, data + offset, (size_t)(len - offset));
    if (count < 0) {
      if (errno == EINTR) {
        continue;
      }
      int code = errno;
      close(fd);
      return formosa_fs_write_error(code);
    }
    offset += (int64_t)count;
  }

  if (close(fd) != 0) {
    return formosa_fs_write_error(errno);
  }

  FsWriteResult result;
  result.ok = true;
  result.code = 0;
  result.bytesWritten = offset;
  return result;
}

FsStatResult fsStat(const char *path) {
  struct stat st;
  if (stat(path, &st) != 0) {
    if (errno == ENOENT) {
      FsStatResult result;
      result.ok = true;
      result.code = 0;
      result.exists = false;
      result.isFile = false;
      result.isDir = false;
      result.size = 0;
      return result;
    }
    return formosa_fs_stat_error(errno);
  }

  FsStatResult result;
  result.ok = true;
  result.code = 0;
  result.exists = true;
  result.isFile = S_ISREG(st.st_mode);
  result.isDir = S_ISDIR(st.st_mode);
  result.size = (int64_t)st.st_size;
  return result;
}

FsReadTextResult fsReadText(const char *path) {
  FsReadBytesResult raw = formosa_fs_read_raw(path);
  if (!raw.ok) {
    return formosa_fs_read_text_error(raw.code);
  }

  if (!formosa_fs_is_valid_utf8(raw.content.data, raw.content.len)) {
    return formosa_fs_read_text_error(EILSEQ);
  }

  char *text = (char *)malloc((size_t)raw.content.len + 1u);
  if (text == NULL) {
    return formosa_fs_read_text_error(ENOMEM);
  }

  if (raw.content.len > 0) {
    memcpy(text, raw.content.data, (size_t)raw.content.len);
  }
  text[raw.content.len] = '\0';

  FsReadTextResult result;
  result.ok = true;
  result.code = 0;
  result.content = text;
  return result;
}

FsWriteResult fsWriteText(const char *path, const char *content) {
  size_t len = strlen(content);
  return formosa_fs_write_raw(path, (const uint8_t *)content, (int64_t)len, O_TRUNC);
}

FsWriteResult fsAppendText(const char *path, const char *content) {
  size_t len = strlen(content);
  return formosa_fs_write_raw(path, (const uint8_t *)content, (int64_t)len, O_APPEND);
}

FsReadBytesResult fsReadBytes(const char *path) {
  return formosa_fs_read_raw(path);
}

FsWriteResult fsWriteBytes(const char *path, formosa_bytes content) {
  return formosa_fs_write_raw(path, content.data, content.len, O_TRUNC);
}

FsWriteResult fsAppendBytes(const char *path, formosa_bytes content) {
  return formosa_fs_write_raw(path, content.data, content.len, O_APPEND);
}

FsPathResult fsCurrentDir(void) {
  long size = pathconf(".", _PC_PATH_MAX);
  if (size < 1) {
    size = 4096;
  }

  char *buffer = (char *)malloc((size_t)size);
  if (buffer == NULL) {
    return formosa_fs_path_result(false, ENOMEM, FORMOSA_FS_EMPTY);
  }

  if (getcwd(buffer, (size_t)size) == NULL) {
    int code = errno;
    free(buffer);
    return formosa_fs_path_result(false, code, FORMOSA_FS_EMPTY);
  }

  return formosa_fs_path_result(true, 0, buffer);
}

FsOpResult fsCreateDir(const char *path) {
  if (mkdir(path, 0777) == 0) {
    return formosa_fs_op_result(true, 0);
  }
  if (errno == EEXIST) {
    struct stat st;
    if (stat(path, &st) == 0 && S_ISDIR(st.st_mode)) {
      return formosa_fs_op_result(true, 0);
    }
  }
  return formosa_fs_op_result(false, errno);
}

FsOpResult fsRemoveFile(const char *path) {
  if (unlink(path) == 0) {
    return formosa_fs_op_result(true, 0);
  }
  return formosa_fs_op_result(false, errno);
}

FsOpResult fsRemoveDir(const char *path) {
  if (rmdir(path) == 0) {
    return formosa_fs_op_result(true, 0);
  }
  return formosa_fs_op_result(false, errno);
}

FsOpResult fsRename(const char *from, const char *to) {
  if (rename(from, to) == 0) {
    return formosa_fs_op_result(true, 0);
  }
  return formosa_fs_op_result(false, errno);
}
