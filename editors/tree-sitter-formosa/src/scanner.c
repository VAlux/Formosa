#include "tree_sitter/parser.h"
#include <stdlib.h>
#include <string.h>

enum Token { NEWLINE, INDENT, DEDENT, TEST, DESCRIPTION, ASSET, REFERENCE, LITERAL_NEWLINE, ASSET_DIRECTIVE, SUITE_NEWLINE, RECOVERY, OPERATOR_BREAK, EXPRESSION_END };

// Every level is exactly two spaces. A newline looks ahead to the next
// nonblank line, then each subsequent scan emits at most one layout token.
typedef struct {
    uint16_t depth, target;
    bool ended;
} State;

void *tree_sitter_formosa_external_scanner_create(void) { return calloc(1, sizeof(State)); }
void tree_sitter_formosa_external_scanner_destroy(void *p) { free(p); }
unsigned tree_sitter_formosa_external_scanner_serialize(void *p, char *buffer) {
    memcpy(buffer, p, sizeof(State));
    return sizeof(State);
}
void tree_sitter_formosa_external_scanner_deserialize(void *p, const char *buffer, unsigned size) {
    if (size == sizeof(State)) memcpy(p, buffer, size);
    else memset(p, 0, sizeof(State));
}

static void advance(TSLexer *l) { l->advance(l, false); }
static bool eol(TSLexer *l) {
    return l->lookahead == '\n' || l->lookahead == '\r' || l->eof(l);
}
static bool consume(TSLexer *l, const char *word) {
    while (*word) {
        if (l->lookahead != *word++) return false;
        advance(l);
    }
    return true;
}
static bool letter(int c) {
    return c == '_' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
}

static bool text(TSLexer *l, const bool *valid) {
    bool asset = valid[ASSET];
    bool consumed = false;
    if (l->get_column(l) == 2) {
        if (l->lookahead == '@') {
            if (!asset) return false;
            l->mark_end(l);
            advance(l);
            if (valid[ASSET_DIRECTIVE] && consume(l, l->lookahead == 'p' ? "path " : "content-type ")) {
                l->result_symbol = ASSET_DIRECTIVE;
                return true;
            }
            consumed = true;
        } else if (valid[TEST] && l->lookahead == 't') {
            if (consume(l, "test") && l->lookahead == ' ') {
                l->mark_end(l);
                while (l->lookahead == ' ') advance(l);
                if (l->lookahead != '=' && !consume(l, ":=")) {
                    l->result_symbol = TEST;
                    return true;
                }
            }
            if (!valid[DESCRIPTION]) return false;
            consumed = true;
        }
    }
    if (!asset && !valid[DESCRIPTION]) return false;
    if (asset && !consumed && l->lookahead == '$') {
        advance(l);
        if (consume(l, "{")) {
            l->mark_end(l);
            if (letter(l->lookahead)) {
                while (letter(l->lookahead) || (l->lookahead >= '0' && l->lookahead <= '9')) advance(l);
                if (consume(l, "()}")) {
                    l->result_symbol = REFERENCE;
                    return true;
                }
            }
        }
        consumed = true;
    }
    while (!eol(l) && (!asset || l->lookahead != '$')) {
        advance(l);
        consumed = true;
    }
    l->mark_end(l);
    l->result_symbol = asset ? ASSET : DESCRIPTION;
    return consumed;
}

// No statement can start with one of these, so the line continues the expression above it. A line with then or else
// does so only inside brackets, because a statement or a conditional can have its own else line.
static bool continues(TSLexer *l, bool bracketed) {
    int c = l->lookahead;
    if (c == '/') {
        advance(l);
        return l->lookahead != '/';
    }
    if (c && strchr("+-*%=!<>)]}", c)) return true;
    if (bracketed && (c == 't' || c == 'e'))
        return consume(l, c == 't' ? "then" : "else") && l->lookahead == ' ';
    if (c != 'a' && c != 'o') return false;
    return consume(l, c == 'a' ? "and" : "or") && l->lookahead == ' ';
}

bool tree_sitter_formosa_external_scanner_scan(void *p, TSLexer *l, const bool *valid) {
    State *s = p;
    if (s->target < s->depth && valid[DEDENT]) {
        s->depth--;
        l->result_symbol = DEDENT;
        return true;
    }
    if (s->target > s->depth && valid[INDENT]) {
        s->depth++;
        l->result_symbol = INDENT;
        return true;
    }
    if (!valid[RECOVERY] && !eol(l) && (valid[DESCRIPTION] || valid[ASSET] || valid[TEST]))
        return text(l, valid);
    if (!valid[NEWLINE] && !valid[LITERAL_NEWLINE] && !valid[SUITE_NEWLINE] && !valid[EXPRESSION_END])
        return false;
    while (l->lookahead == ' ' || l->lookahead == '\t') l->advance(l, true);
    if (!eol(l) || s->ended) return false;
    bool literal = valid[LITERAL_NEWLINE] && !valid[RECOVERY];
    unsigned spaces;
    do {
        if (l->lookahead == '\r') advance(l);
        if (l->lookahead == '\n') advance(l);
        spaces = 0;
        while (l->lookahead == ' ') {
            if (literal && spaces == 2) break;
            advance(l);
            spaces++;
        }
    } while (!l->eof(l) && eol(l));
    if (!l->eof(l) &&
        (spaces % 2 || spaces > 2 * (s->depth + 1) || (!literal && l->lookahead == '\t')))
        return false;
    if (valid[EXPRESSION_END] && !valid[RECOVERY] && !literal && !l->eof(l)) {
        l->mark_end(l);
        if (continues(l, !valid[NEWLINE] && !valid[SUITE_NEWLINE])) {
            l->result_symbol = OPERATOR_BREAK;
            return true;
        }
    }
    // An unfinished RHS must not consume the next declaration as a continuation.
    bool suite = valid[SUITE_NEWLINE] && !valid[RECOVERY] && !l->eof(l) && spaces > 2 * s->depth;
    if (!suite && !literal && !valid[NEWLINE]) return false;
    s->ended = l->eof(l);
    s->target = s->ended ? 0 : (spaces + 1) / 2;
    l->result_symbol = literal ? LITERAL_NEWLINE : suite ? SUITE_NEWLINE : NEWLINE;
    return true;
}
