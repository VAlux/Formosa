#!/usr/bin/env bash
# Package a native compiler with private, relocatable Go and Z3 toolchains.
set -euo pipefail
cd "$(dirname "$0")/.."

case "$(uname -s)-$(uname -m)" in
  Darwin-arm64) target=darwin-arm64 ;;
  *) echo "Unsupported release host. Build on an Apple Silicon Mac." >&2; exit 1 ;;
esac

compiler=modules/cli/target/formosa
go_root=$(cd "${1:?Pass the root of a clean Go 1.26 distribution}" && pwd -P)
if [[ ! -x "$compiler" || ! -x "$go_root/bin/go" || ! -x "$go_root/bin/gofmt" ]] ||
   ! grep -Eq '^go1\.26\.[0-9]+$' "$go_root/VERSION" ||
   [[ ! -x "$go_root/pkg/tool/darwin_arm64/compile" || ! -f "$go_root/LICENSE" ]]; then
  echo "Build Formosa and supply a Go 1.26.x darwin/arm64 SDK." >&2
  exit 1
fi

mkdir -p dist
stage=$(mktemp -d "$PWD/dist/.stage.XXXXXXXX")
trap 'rm -rf "$stage"' EXIT
package="$stage/formosa"
mkdir -p "$package/bin" "$package/toolchains"
cp "$compiler" "$package/bin/formosa"
cp LICENSE "$package/"
./scripts/prepare-z3.sh "$package/toolchains/z3"
cp -R "$go_root" "$package/toolchains/go"

archive="formosa-$target.tar.gz"
COPYFILE_DISABLE=1 tar -czf "dist/$archive" -C "$stage" formosa
cp scripts/install.sh dist/
(cd dist && shasum -a 256 "$archive" > "$archive.sha256")
echo "Built dist/$archive"
