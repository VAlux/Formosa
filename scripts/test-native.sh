#!/usr/bin/env bash
# Exercise the downloadable files without writing to the user's home or project.
set -euo pipefail
cd "$(dirname "$0")/.."
dist="$PWD/dist"
skill="$PWD/skills/formosa"
formosa_version=$(sed -n 's/^ *version := "\(.*\)",$/\1/p' build.sbt)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
export HOME="$work/test home"
mkdir -p "$HOME" "$work/project" "$work/bad"
cp examples/{calorie-goal,verified-clamp,verification-overflow}.fz "$work/project/"
cp examples/{verified-induction,verified-projections,verified-explicit}.fz examples/verified-explicit.proof "$work/project/"
echo corrupt > "$work/bad/z3.zip"
if FORMOSA_Z3_ARCHIVE="$work/bad/z3.zip" ./scripts/prepare-z3.sh "$work/z3" > "$work/z3.log" 2>&1; then
  echo "Accepted a corrupt Z3 download" >&2
  exit 1
fi
grep -q 'SHA-256 verification failed' "$work/z3.log"
test ! -e "$work/z3/bin/z3"
cd "$work/project"

# Older systems must be rejected before anything is installed.
mkdir "$work/old-macos"
printf '#!/bin/sh\necho "$FAKE_MACOS"\n' > "$work/old-macos/sw_vers"
chmod +x "$work/old-macos/sw_vers"
for version in 12.7.6 13.2.1; do
  if FAKE_MACOS=$version PATH="$work/old-macos:$PATH" sh "$dist/install.sh" "file://${dist// /%20}" > "$work/old.log" 2>&1; then
    echo "Installed on unsupported macOS $version" >&2
    exit 1
  fi
  grep -Fq "requires macOS 13.3 or later. This Mac runs macOS $version." "$work/old.log"
done
test ! -e "$HOME/.local"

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

sh "$dist/install.sh" "file://${dist// /%20}"
compiler=$(readlink "$HOME/.local/bin/formosa")
# Every bundled executable must run on the oldest macOS the installer accepts.
for binary in "$compiler" "${compiler%/bin/formosa}"/toolchains/{z3/bin/z3,go/bin/go,go/bin/gofmt}; do
  otool -l "$binary" | awk -v file="$binary" '
    $1 == "minos" { found = 1; split($2, v, "."); if (v[1] > 13 || (v[1] == 13 && v[2] > 3)) bad = $2 }
    END { if (!found || bad) { print file " needs macOS " (bad ? bad : "unknown") > "/dev/stderr"; exit 1 } }'
done
sh "$dist/install.sh" "file://${dist// /%20}"
test "$(readlink "$HOME/.local/bin/formosa")" = "$compiler"

# An incomplete release with a valid checksum must leave the active installation intact.
(
  cd "$work/bad"
  mkdir -p formosa/bin
  cp "$compiler" formosa/bin/
  for checksum in *.sha256; do
    tar -czf "${checksum%.sha256}" formosa
    shasum -a 256 "${checksum%.sha256}" > "$checksum"
  done
)
if sh "$dist/install.sh" "file://${work// /%20}/bad" > "$work/incomplete.log" 2>&1; then
  echo "Installed an archive without Z3" >&2
  exit 1
fi
grep -q 'Incomplete Formosa archive' "$work/incomplete.log"
test "$(readlink "$HOME/.local/bin/formosa")" = "$compiler"

# No JDK, system Go or Z3, C compiler, developer config or warm caches.
run_formosa() {
  env -i HOME="$HOME" TMPDIR="$work" PATH="$HOME/.local/bin" \
    GOROOT=/missing GOFLAGS=-invalid formosa "$@"
}
test "$(run_formosa --version)" = "formosa $formosa_version"
run_formosa install-skill "$HOME/.agents/skills"
diff -r -x .DS_Store "$skill" "$HOME/.agents/skills/formosa"
test ! -e .formosa
run_formosa verify verified-clamp.fz --flow Main | tee "$work/verify.log"
grep -Fq 'Verified 1 flow under 1 block assumption.' "$work/verify.log"
if run_formosa verify verification-overflow.fz > "$work/overflow.log" 2>&1; then
  echo "Unexpected proof of signed overflow" >&2
  exit 1
fi
grep -Fq 'result = -2147483648' "$work/overflow.log"
run_formosa verify verified-induction.fz > "$work/induction.log"
grep -Fq 'strict decrease of i at recur' "$work/induction.log"
run_formosa verify verified-projections.fz > "$work/projections.log"
grep -Fq 'index in [0, 2)' "$work/projections.log"
if run_formosa verify verified-explicit.fz > "$work/required.log" 2>&1; then
  echo "Skipped a required explicit proof" >&2
  exit 1
fi
grep -Fq -- '--proofs' "$work/required.log"
if [[ -n "${FORMOSA_ANTT_HOME:-}" ]]; then
  env -i HOME="$HOME" TMPDIR="$work" PATH="$HOME/.local/bin" FORMOSA_ANTT_HOME="$FORMOSA_ANTT_HOME" \
    formosa verify verified-explicit.fz --proofs verified-explicit.proof --timeout 30 > "$work/explicit.log"
  grep -Fq 'Verified 2 flows under 0 block assumptions.' "$work/explicit.log"
fi
test ! -e .formosa

# The package must prefer its own solver even when PATH contains another executable.
solver="${compiler%/bin/formosa}/toolchains/z3/bin/z3"
test -s "${solver%/bin/z3}/LICENSE.txt"
ln -s /usr/bin/false "$HOME/.local/bin/z3"
run_formosa verify verified-clamp.fz > "$work/precedence.log"
mv "$solver" "$work/alternate z3"
if run_formosa verify verified-clamp.fz > "$work/missing.log" 2>&1; then
  echo "Unexpected proof without bundled Z3" >&2
  exit 1
fi
grep -Fq 'Reinstall Formosa' "$work/missing.log"
env -i HOME="$HOME" TMPDIR="$work" PATH="$HOME/.local/bin" FORMOSA_Z3_PATH="$work/alternate z3" \
  formosa verify verified-clamp.fz > "$work/override.log"
grep -Fq 'Verified 1 flow' "$work/override.log"

# Reinstalling the same release restores the solver without modifying the damaged copy.
sh "$dist/install.sh" "file://${dist// /%20}"
test ! -e "$solver"
run_formosa verify verified-clamp.fz > "$work/restored.log"
grep -Fq 'Verified 1 flow' "$work/restored.log"

run_formosa parse calorie-goal.fz > "$work/parse.log"
run_formosa test calorie-goal.fz | tee "$work/test.log"
grep -Fq "flow 'Main' tests passed" "$work/test.log"
