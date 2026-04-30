typedef struct {
  const char* input;
  size_t pos;
  FmArena* arena;
  char* error;
  size_t error_cap;
} FmJsonParser;

static void fm_json_skip_ws(FmJsonParser* p) {
  while (p->input[p->pos] == ' ' || p->input[p->pos] == '\n' || p->input[p->pos] == '\r' || p->input[p->pos] == '\t') p->pos++;
}

static bool fm_json_match(FmJsonParser* p, const char* text) {
  size_t len = strlen(text);
  if (strncmp(p->input + p->pos, text, len) == 0) {
    p->pos += len;
    return true;
  }
  return false;
}

static char* fm_json_parse_string_raw(FmJsonParser* p) {
  if (p->input[p->pos] != '"') {
    fm_set_error(p->error, p->error_cap, "expected string");
    return NULL;
  }
  p->pos++;
  __fm_string_builder sb;
  __fm_sb_init(&sb);
  while (p->input[p->pos] && p->input[p->pos] != '"') {
    unsigned char ch = (unsigned char)p->input[p->pos++];
    if (ch == '\\') {
      char esc = p->input[p->pos++];
      switch (esc) {
        case '"': __fm_sb_append_char(&sb, '"'); break;
        case '\\': __fm_sb_append_char(&sb, '\\'); break;
        case '/': __fm_sb_append_char(&sb, '/'); break;
        case 'b': __fm_sb_append_char(&sb, '\b'); break;
        case 'f': __fm_sb_append_char(&sb, '\f'); break;
        case 'n': __fm_sb_append_char(&sb, '\n'); break;
        case 'r': __fm_sb_append_char(&sb, '\r'); break;
        case 't': __fm_sb_append_char(&sb, '\t'); break;
        case 'u':
          for (int i = 0; i < 4 && p->input[p->pos]; ++i) p->pos++;
          __fm_sb_append_char(&sb, '?');
          break;
        default:
          free((void*)__fm_sb_finish(&sb));
          fm_set_error(p->error, p->error_cap, "invalid string escape");
          return NULL;
      }
    } else {
      if (ch < 0x20) {
        free((void*)__fm_sb_finish(&sb));
        fm_set_error(p->error, p->error_cap, "invalid string control character");
        return NULL;
      }
      __fm_sb_append_char(&sb, (char)ch);
    }
  }
  if (p->input[p->pos] != '"') {
    free((void*)__fm_sb_finish(&sb));
    fm_set_error(p->error, p->error_cap, "unterminated string");
    return NULL;
  }
  p->pos++;
  const char* tmp = __fm_sb_finish(&sb);
  char* out = fm_arena_strdup(p->arena, tmp);
  free((void*)tmp);
  return out;
}

static FmValue* fm_json_parse_value_internal(FmJsonParser* p);

static FmValue* fm_json_parse_array(FmJsonParser* p) {
  p->pos++;
  FmValue* arr = fm_value_array(p->arena);
  fm_json_skip_ws(p);
  if (p->input[p->pos] == ']') {
    p->pos++;
    return arr;
  }
  while (p->input[p->pos]) {
    FmValue* item = fm_json_parse_value_internal(p);
    if (!item) return NULL;
    fm_array_add(p->arena, arr, item);
    fm_json_skip_ws(p);
    if (p->input[p->pos] == ']') {
      p->pos++;
      return arr;
    }
    if (p->input[p->pos] != ',') {
      fm_set_error(p->error, p->error_cap, "expected array comma");
      return NULL;
    }
    p->pos++;
  }
  fm_set_error(p->error, p->error_cap, "unterminated array");
  return NULL;
}

static FmValue* fm_json_parse_object(FmJsonParser* p) {
  p->pos++;
  FmValue* obj = fm_value_object(p->arena);
  fm_json_skip_ws(p);
  if (p->input[p->pos] == '}') {
    p->pos++;
    return obj;
  }
  while (p->input[p->pos]) {
    fm_json_skip_ws(p);
    char* key = fm_json_parse_string_raw(p);
    if (!key) return NULL;
    fm_json_skip_ws(p);
    if (p->input[p->pos] != ':') {
      fm_set_error(p->error, p->error_cap, "expected object colon");
      return NULL;
    }
    p->pos++;
    FmValue* item = fm_json_parse_value_internal(p);
    if (!item) return NULL;
    fm_object_add(p->arena, obj, key, item);
    fm_json_skip_ws(p);
    if (p->input[p->pos] == '}') {
      p->pos++;
      return obj;
    }
    if (p->input[p->pos] != ',') {
      fm_set_error(p->error, p->error_cap, "expected object comma");
      return NULL;
    }
    p->pos++;
  }
  fm_set_error(p->error, p->error_cap, "unterminated object");
  return NULL;
}

static FmValue* fm_json_parse_number(FmJsonParser* p) {
  char* end = NULL;
  double number = strtod(p->input + p->pos, &end);
  if (end == p->input + p->pos) {
    fm_set_error(p->error, p->error_cap, "expected number");
    return NULL;
  }
  p->pos = (size_t)(end - p->input);
  return fm_value_number(p->arena, number);
}

static FmValue* fm_json_parse_value_internal(FmJsonParser* p) {
  fm_json_skip_ws(p);
  char ch = p->input[p->pos];
  if (ch == '"') {
    char* text = fm_json_parse_string_raw(p);
    return text ? fm_value_string_borrowed(p->arena, text) : NULL;
  }
  if (ch == '{') return fm_json_parse_object(p);
  if (ch == '[') return fm_json_parse_array(p);
  if (ch == '-' || (ch >= '0' && ch <= '9')) return fm_json_parse_number(p);
  if (fm_json_match(p, "true")) return fm_value_bool(p->arena, true);
  if (fm_json_match(p, "false")) return fm_value_bool(p->arena, false);
  if (fm_json_match(p, "null")) return fm_value_null(p->arena);
  fm_set_error(p->error, p->error_cap, "unexpected JSON token");
  return NULL;
}

static FmValue* fm_json_parse(FmArena* arena, const char* input, char* error, size_t error_cap) {
  if (!input) {
    fm_set_error(error, error_cap, "JSON input is null");
    return NULL;
  }
  FmJsonParser parser = { .input = input, .pos = 0, .arena = arena, .error = error, .error_cap = error_cap };
  FmValue* value = fm_json_parse_value_internal(&parser);
  if (!value) return NULL;
  fm_json_skip_ws(&parser);
  if (parser.input[parser.pos] != '\0') {
    fm_set_error(error, error_cap, "trailing JSON content");
    return NULL;
  }
  return value;
}
