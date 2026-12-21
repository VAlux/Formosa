#!/usr/bin/env bash
# Build an isolated pair of external checkers from the reviewed archive.
set -euo pipefail
cd "$(dirname "$0")/.."
revision=$(cat modules/verifier-antt/src/main/resources/antt/revision.txt)
expected=4e5d430bc3da0ac290af65d97899923e08cb2941e95258d198666c8b752446f0
dest=${1:-"$PWD/target/antt"}
mkdir -p "$dest"
dest=$(cd "$dest" && pwd -P)
work=$(mktemp -d "$dest/.build.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
archive=${FORMOSA_ANTT_ARCHIVE:-"$work/rattle.tar.gz"}
if [[ -z "${FORMOSA_ANTT_ARCHIVE:-}" ]]; then
  curl -fsSL --retry 3 "https://codeload.github.com/anthropics/rattle/tar.gz/$revision" -o "$archive"
fi
actual=$(shasum -a 256 < "$archive")
if [[ "${actual%% *}" != "$expected" ]]; then
  echo "SHA-256 verification failed for AnTT $revision" >&2
  exit 1
fi

tar -xzf "$archive" -C "$work" --strip-components 1 "rattle-$revision/antt"
cd "$work/antt"
export CARGO_PROFILE_RELEASE_OVERFLOW_CHECKS=true
export CARGO_TARGET_DIR="$work/target"
cargo +stable build --locked --release -p antt -p antt-core
mkdir -p "$dest/bin"
for tool in antt antt-core; do
  cp "$CARGO_TARGET_DIR/release/$tool" "$dest/bin/"
done
cp LICENSE NOTICE.md "$dest/"
cd "$dest"
{
  echo "$revision"
  shasum -a 256 bin/antt bin/antt-core
} > "$work/manifest"
mv "$work/manifest" manifest
printf 'export FORMOSA_ANTT_HOME="%s"\n' "$dest"
