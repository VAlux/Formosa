#!/bin/sh
set -eu
cd "$(dirname "$0")"
data=$(nvim --headless -u NONE -i NONE -n +'lua io.write(vim.fn.stdpath("data"))' +qa)
[ -n "$data" ] || exit 1
dest="$data/site/pack/formosa/start/formosa"
case "${1:-install}" in
  install|update) ;;
  uninstall)
    rm -rf "$dest"
    echo "Removed $dest"
    exit 0 ;;
  *) echo "Usage: $0 [install|update|uninstall]" >&2; exit 2 ;;
esac
case "$(uname -s)" in
  Darwin) shared=-dynamiclib ;;
  Linux) shared=-shared ;;
  *) echo "Expected macOS or Linux" >&2; exit 1 ;;
esac
src=../tree-sitter-formosa/src
mkdir -p "$dest/parser" "$dest/queries/formosa" "$dest/ftplugin" "$dest/ftdetect"
tmp=$(mktemp "$dest/parser/formosa.XXXXXX")
trap 'rm -f "$tmp"' EXIT
"${CC:-cc}" -std=c11 -O2 -fPIC "$shared" -I"$src" "$src/parser.c" "$src/scanner.c" -o "$tmp"
mv "$tmp" "$dest/parser/formosa.so"
cp queries/formosa/highlights.scm "$dest/queries/formosa/"
cp ftplugin/formosa.lua "$dest/ftplugin/"
cp ftdetect/formosa.lua "$dest/ftdetect/"
echo "Installed $dest. Restart Neovim to load the parser."
