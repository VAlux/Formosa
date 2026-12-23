#!/bin/sh
set -eu
cd "$(dirname "$0")"
root=$(git rev-parse --show-toplevel)
rev=$(git rev-parse HEAD)
git cat-file -e "$rev:editors/tree-sitter-formosa/src/parser.c"
src=../tree-sitter-formosa/src
if ! git diff --quiet "$rev" -- "$src" languages/formosa; then
  echo "Commit the generated grammar and Zed language files together before preparing the extension." >&2
  exit 1
fi

dest="$root/.formosa/zed/formosa"
wasm="$dest/grammars/formosa.wasm"
if [ -n "${WASI_SDK_PATH:-}" ]; then
  # Compile before updating the live extension. A failed build must leave the old query and parser paired.
  mkdir -p "$dest/grammars"
  tmp=$(mktemp "$dest/grammars/.formosa.XXXXXX")
  trap 'rm -f "$tmp"' EXIT
  "$WASI_SDK_PATH/bin/clang" --target=wasm32-wasi -O2 -fPIC -shared -nostdlib \
    -Wl,--no-entry -Wl,--allow-undefined -Wl,--export=tree_sitter_formosa -Wl,--strip-all \
    -I"$src" "$src/parser.c" "$src/scanner.c" -o "$tmp"
  mv "$tmp" "$wasm"
elif [ -f "$wasm" ]; then
  # Zed symlinks dev extensions. Copying a newer query into a live install can disable detection on restart.
  previous=$(sed -n 's/^rev = "\([0-9a-f]*\)"$/\1/p' "$dest/extension.toml" 2>/dev/null || true)
  if [ -z "$previous" ] || ! git diff --quiet "$previous" "$rev" -- "$src" 2>/dev/null ||
      ! cmp -s languages/formosa/highlights.scm "$dest/languages/formosa/highlights.scm"; then
    dest=$(mktemp -d "$root/.formosa/zed/formosa.XXXXXX")
    echo "Kept the installed grammar and queries together. Install the printed directory as a dev extension." >&2
  fi
fi
mkdir -p "$dest/languages/formosa"
cp languages/formosa/*.toml languages/formosa/*.scm "$dest/languages/formosa/"
awk -v root="$root" -v rev="$rev" '
  /^\[grammars.formosa\]/ { grammar = 1 }
  grammar && /^repository =/ { print "repository = \"file://" root "\""; next }
  grammar && /^rev =/ { print "rev = \"" rev "\""; next }
  { print }
' extension.toml > "$dest/extension.toml"
echo "$dest"
