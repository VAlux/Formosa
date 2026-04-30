static void __fm_sb_append_html_escaped(__fm_string_builder* sb, const char* text) {
  if (!text) return;
  for (const unsigned char* p = (const unsigned char*)text; *p; ++p) {
    switch (*p) {
      case '&': __fm_sb_append(sb, "&amp;"); break;
      case '<': __fm_sb_append(sb, "&lt;"); break;
      case '>': __fm_sb_append(sb, "&gt;"); break;
      case '"': __fm_sb_append(sb, "&quot;"); break;
      case '\'': __fm_sb_append(sb, "&#39;"); break;
      default: __fm_sb_append_char(sb, (char)*p); break;
    }
  }
}
