#!/usr/bin/env bash
# Stage only the standalone solver and its license from the pinned upstream release.
set -euo pipefail

dest=${1:?Pass a destination directory for the private Z3 toolchain}
version=5.5.0
case "$(uname -s)-$(uname -m)" in
  Darwin-arm64)
    release="z3-$version-arm64-osx-13.3"
    expected=ee0afc8a316653cf3b81a6aeb715d69fe910b761465d2e9f0d8d42de2e6bc44b
    ;;
  *) echo "No pinned Z3 distribution for this host." >&2; exit 1 ;;
esac

cache="$(dirname "$0")/../target"
download=
archive=${FORMOSA_Z3_ARCHIVE:-"$cache/$release.zip"}
if [[ -z "${FORMOSA_Z3_ARCHIVE:-}" && ! -f "$archive" ]]; then
  mkdir -p "$cache"
  download=$(mktemp "$cache/.z3.XXXXXXXX")
  trap 'rm -f "$download"' EXIT
  curl -fsSL --retry 3 "https://github.com/Z3Prover/z3/releases/download/z3-$version/$release.zip" -o "$download"
  archive=$download
fi

actual=$(shasum -a 256 < "$archive")
if [[ "${actual%% *}" != "$expected" ]]; then
  echo "SHA-256 verification failed for $release.zip. Check $archive." >&2
  exit 1
fi
if [[ -n "$download" ]]; then
  archive="$cache/$release.zip"
  mv "$download" "$archive"
fi

mkdir -p "$dest/bin"
unzip -p "$archive" "$release/LICENSE.txt" > "$dest/LICENSE.txt"
unzip -p "$archive" "$release/bin/z3" > "$dest/bin/z3"
chmod 755 "$dest/bin/z3"
test -s "$dest/LICENSE.txt"
"$dest/bin/z3" -version
