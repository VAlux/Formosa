typedef struct {
  char* data;
  size_t len;
  size_t cap;
} __fm_string_builder;

static void __fm_sb_init(__fm_string_builder* sb) {
  sb->cap = 128;
  sb->len = 0;
  sb->data = (char*)malloc(sb->cap);
  if (!sb->data) abort();
  sb->data[0] = '\0';
}

static void __fm_sb_reserve(__fm_string_builder* sb, size_t extra) {
  size_t needed = sb->len + extra + 1;
  if (needed <= sb->cap) return;
  while (sb->cap < needed) sb->cap *= 2;
  char* next = (char*)realloc(sb->data, sb->cap);
  if (!next) abort();
  sb->data = next;
}

static void __fm_sb_append_len(__fm_string_builder* sb, const char* text, size_t len) {
  if (!text || len == 0) return;
  __fm_sb_reserve(sb, len);
  memcpy(sb->data + sb->len, text, len);
  sb->len += len;
  sb->data[sb->len] = '\0';
}

static void __fm_sb_append(__fm_string_builder* sb, const char* text) {
  if (!text) return;
  __fm_sb_append_len(sb, text, strlen(text));
}

static void __fm_sb_append_char(__fm_string_builder* sb, char ch) {
  __fm_sb_reserve(sb, 1);
  sb->data[sb->len++] = ch;
  sb->data[sb->len] = '\0';
}

static const char* __fm_sb_finish(__fm_string_builder* sb) {
  __fm_sb_reserve(sb, 0);
  sb->data[sb->len] = '\0';
  return sb->data;
}
