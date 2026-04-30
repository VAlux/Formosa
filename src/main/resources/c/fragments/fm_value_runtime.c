typedef struct FmArenaChunk {
  struct FmArenaChunk* next;
  size_t used;
  size_t cap;
  unsigned char data[];
} FmArenaChunk;

typedef struct {
  FmArenaChunk* chunks;
} FmArena;

typedef enum {
  FM_VALUE_NULL,
  FM_VALUE_BOOL,
  FM_VALUE_NUMBER,
  FM_VALUE_STRING,
  FM_VALUE_ARRAY,
  FM_VALUE_OBJECT
} FmValueKind;

typedef struct FmValue FmValue;

typedef struct FmObjectField {
  const char* key;
  FmValue* value;
  struct FmObjectField* next;
} FmObjectField;

typedef struct {
  size_t len;
  size_t cap;
  FmValue** items;
} FmArray;

typedef struct {
  FmObjectField* first;
  FmObjectField* last;
} FmObject;

struct FmValue {
  FmValueKind kind;
  union {
    bool boolean;
    double number;
    const char* string;
    FmArray array;
    FmObject object;
  } as;
};

static void fm_arena_init(FmArena* arena) {
  arena->chunks = NULL;
}

static void fm_arena_free(FmArena* arena) {
  FmArenaChunk* chunk = arena->chunks;
  while (chunk) {
    FmArenaChunk* next = chunk->next;
    free(chunk);
    chunk = next;
  }
  arena->chunks = NULL;
}

static void* fm_arena_alloc(FmArena* arena, size_t size) {
  size_t aligned = (size + 7u) & ~((size_t)7u);
  FmArenaChunk* chunk = arena->chunks;
  if (!chunk || chunk->used + aligned > chunk->cap) {
    size_t cap = aligned > 4096u ? aligned : 4096u;
    chunk = (FmArenaChunk*)malloc(sizeof(FmArenaChunk) + cap);
    if (!chunk) abort();
    chunk->next = arena->chunks;
    chunk->used = 0;
    chunk->cap = cap;
    arena->chunks = chunk;
  }
  void* ptr = chunk->data + chunk->used;
  chunk->used += aligned;
  memset(ptr, 0, size);
  return ptr;
}

static char* fm_arena_strdup(FmArena* arena, const char* text) {
  size_t len = text ? strlen(text) : 0;
  char* copy = (char*)fm_arena_alloc(arena, len + 1);
  if (len > 0) memcpy(copy, text, len);
  copy[len] = '\0';
  return copy;
}

static char* __fm_json_strdup(const char* text) {
  size_t len = text ? strlen(text) : 0;
  char* copy = (char*)malloc(len + 1);
  if (!copy) return NULL;
  if (len > 0) memcpy(copy, text, len);
  copy[len] = '\0';
  return copy;
}

static bool fm_set_error(char* error, size_t cap, const char* message) {
  if (error && cap > 0) {
    snprintf(error, cap, "%s", message ? message : "JSON error");
  }
  return false;
}

static FmValue* fm_value_new(FmArena* arena, FmValueKind kind) {
  FmValue* value = (FmValue*)fm_arena_alloc(arena, sizeof(FmValue));
  value->kind = kind;
  return value;
}

static FmValue* fm_value_null(FmArena* arena) {
  return fm_value_new(arena, FM_VALUE_NULL);
}

static FmValue* fm_value_bool(FmArena* arena, bool boolean) {
  FmValue* value = fm_value_new(arena, FM_VALUE_BOOL);
  value->as.boolean = boolean;
  return value;
}

static FmValue* fm_value_number(FmArena* arena, double number) {
  FmValue* value = fm_value_new(arena, FM_VALUE_NUMBER);
  value->as.number = number;
  return value;
}

static FmValue* fm_value_string_borrowed(FmArena* arena, const char* text) {
  FmValue* value = fm_value_new(arena, FM_VALUE_STRING);
  value->as.string = text ? text : "";
  return value;
}

static FmValue* fm_value_string(FmArena* arena, const char* text) {
  return fm_value_string_borrowed(arena, fm_arena_strdup(arena, text ? text : ""));
}

static FmValue* fm_value_array(FmArena* arena) {
  FmValue* value = fm_value_new(arena, FM_VALUE_ARRAY);
  value->as.array.len = 0;
  value->as.array.cap = 0;
  value->as.array.items = NULL;
  return value;
}

static FmValue* fm_value_object(FmArena* arena) {
  FmValue* value = fm_value_new(arena, FM_VALUE_OBJECT);
  value->as.object.first = NULL;
  value->as.object.last = NULL;
  return value;
}

static void fm_array_add(FmArena* arena, FmValue* array, FmValue* item) {
  if (array->as.array.len == array->as.array.cap) {
    size_t next_cap = array->as.array.cap == 0 ? 4 : array->as.array.cap * 2;
    FmValue** next = (FmValue**)fm_arena_alloc(arena, sizeof(FmValue*) * next_cap);
    if (array->as.array.items && array->as.array.len > 0) {
      memcpy(next, array->as.array.items, sizeof(FmValue*) * array->as.array.len);
    }
    array->as.array.items = next;
    array->as.array.cap = next_cap;
  }
  array->as.array.items[array->as.array.len++] = item;
}

static void fm_object_add(FmArena* arena, FmValue* object, const char* key, FmValue* item) {
  FmObjectField* field = (FmObjectField*)fm_arena_alloc(arena, sizeof(FmObjectField));
  field->key = fm_arena_strdup(arena, key);
  field->value = item;
  field->next = NULL;
  if (object->as.object.last) object->as.object.last->next = field;
  else object->as.object.first = field;
  object->as.object.last = field;
}

static FmValue* fm_object_get(FmValue* object, const char* key) {
  if (!object || object->kind != FM_VALUE_OBJECT) return NULL;
  for (FmObjectField* field = object->as.object.first; field; field = field->next) {
    if (strcmp(field->key, key) == 0) return field->value;
  }
  return NULL;
}

static void fm_json_append_value(__fm_string_builder* sb, FmValue* value);

static void fm_json_append_value(__fm_string_builder* sb, FmValue* value) {
  if (!value) {
    __fm_sb_append(sb, "null");
    return;
  }
  switch (value->kind) {
    case FM_VALUE_NULL:
      __fm_sb_append(sb, "null");
      break;
    case FM_VALUE_BOOL:
      __fm_sb_append(sb, value->as.boolean ? "true" : "false");
      break;
    case FM_VALUE_NUMBER: {
      char tmp[64];
      snprintf(tmp, sizeof(tmp), "%.17g", value->as.number);
      __fm_sb_append(sb, tmp);
      break;
    }
    case FM_VALUE_STRING:
      __fm_json_append_escaped_string(sb, value->as.string);
      break;
    case FM_VALUE_ARRAY:
      __fm_sb_append_char(sb, '[');
      for (size_t i = 0; i < value->as.array.len; ++i) {
        if (i > 0) __fm_sb_append_char(sb, ',');
        fm_json_append_value(sb, value->as.array.items[i]);
      }
      __fm_sb_append_char(sb, ']');
      break;
    case FM_VALUE_OBJECT: {
      __fm_sb_append_char(sb, '{');
      bool first = true;
      for (FmObjectField* field = value->as.object.first; field; field = field->next) {
        if (!first) __fm_sb_append_char(sb, ',');
        first = false;
        __fm_json_append_escaped_string(sb, field->key);
        __fm_sb_append_char(sb, ':');
        fm_json_append_value(sb, field->value);
      }
      __fm_sb_append_char(sb, '}');
      break;
    }
  }
}

static const char* fm_json_stringify(FmValue* value) {
  __fm_string_builder sb;
  __fm_sb_init(&sb);
  fm_json_append_value(&sb, value);
  return __fm_sb_finish(&sb);
}
