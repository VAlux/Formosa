static void __fm_json_append_escaped_string(__fm_string_builder* sb, const char* text) {
  __fm_sb_append_char(sb, '"');
  if (text) {
    for (const unsigned char* p = (const unsigned char*)text; *p; ++p) {
      switch (*p) {
        case '"': __fm_sb_append(sb, "\\\""); break;
        case '\\': __fm_sb_append(sb, "\\\\"); break;
        case '\n': __fm_sb_append(sb, "\\n"); break;
        case '\r': __fm_sb_append(sb, "\\r"); break;
        case '\t': __fm_sb_append(sb, "\\t"); break;
        default:
          if (*p < 0x20) {
            char tmp[8];
            snprintf(tmp, sizeof(tmp), "\\u%04x", (unsigned int)*p);
            __fm_sb_append(sb, tmp);
          } else {
            __fm_sb_append_char(sb, (char)*p);
          }
      }
    }
  }
  __fm_sb_append_char(sb, '"');
}
