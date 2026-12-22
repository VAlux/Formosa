#!/bin/sh
set -eu
cd "$(dirname "$0")"
root=$(git rev-parse --show-toplevel)
rev=$(git rev-parse HEAD)
git cat-file -e "$rev:editors/tree-sitter-formosa/src/parser.c"
dest="$root/.formosa/zed/formosa"
mkdir -p "$dest/languages/formosa"
cp languages/formosa/*.toml languages/formosa/*.scm "$dest/languages/formosa/"
awk -v root="$root" -v rev="$rev" '
  /^\[grammars.formosa\]/ { grammar = 1 }
  grammar && /^repository =/ { print "repository = \"file://" root "\""; next }
  grammar && /^rev =/ { print "rev = \"" rev "\""; next }
  { print }
' extension.toml > "$dest/extension.toml"
echo "$dest"
