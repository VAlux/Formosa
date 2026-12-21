#!/usr/bin/env bash
# Exercise the downloadable files without writing to the user's home or project.
set -euo pipefail
cd "$(dirname "$0")/.."
dist="$PWD/dist"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
export HOME="$work/test home"
mkdir -p "$HOME" "$work/project" "$work/bad"
cp examples/first.fz "$work/project/"
cd "$work/project"

# A bad download must never become the active compiler.
cp "$dist"/*.sha256 "$work/bad/"
for checksum in "$work/bad/"*.sha256; do
  echo corrupt > "${checksum%.sha256}"
done
if sh "$dist/install.sh" "file://${work// /%20}/bad" > "$work/failure.log" 2>&1; then
  echo "Installed a corrupt archive" >&2
  exit 1
fi
grep -q 'SHA-256 verification failed' "$work/failure.log"
test ! -L "$HOME/.local/bin/formosa"

for attempt in 1 2; do
  sh "$dist/install.sh" "file://${dist// /%20}"
done

# No JDK, system Go, C compiler, developer config or warm caches.
run_formosa() {
  env -i HOME="$HOME" TMPDIR="$work" PATH="$HOME/.local/bin" \
    GOROOT=/missing GOFLAGS=-invalid formosa "$@"
}
run_formosa parse first.fz > "$work/parse.log"
run_formosa test first.fz | tee "$work/test.log"
grep -Fq "flow 'Main' tests passed" "$work/test.log"
