#!/bin/sh
set -eu
cd "$(dirname "$0")"
query=tree-sitter-formosa/queries/highlights.scm
cp "$query" neovim/queries/formosa/highlights.scm
sed -e 's/@variable.parameter/@variable/g' -e 's/@function.call/@function/g' \
    -e 's/@type.builtin/@type/g' -e 's/@boolean/@constant.builtin/g' \
    -e 's/@label/@title/g' "$query" > zed/languages/formosa/highlights.scm
