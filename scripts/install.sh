#!/bin/sh
# Install the latest release, or pass a release asset directory URL for an offline mirror.
set -eu

complete_install() {
  [ -x "$1/bin/formosa" ] && [ -x "$1/toolchains/z3/bin/z3" ] &&
    [ -s "$1/toolchains/z3/LICENSE.txt" ]
}

install_formosa() {
  case "$(uname -s)-$(uname -m)" in
    Darwin-arm64) target=darwin-arm64 ;;
    *) echo "Formosa currently ships for Apple Silicon Macs only. Use a native arm64 shell." >&2; exit 1 ;;
  esac

  # Keep in sync with the deployment target in build.sbt.
  macos=$(sw_vers -productVersion)
  if ! printf '%s\n' "$macos" | awk -F. '{ exit !($1 > 13 || ($1 == 13 && $2 >= 3)) }'; then
    echo "Formosa requires macOS 13.3 or later. This Mac runs macOS $macos." >&2
    exit 1
  fi

  base=${1:-https://github.com/VAlux/Formosa/releases/latest/download}
  archive=formosa-$target.tar.gz
  root="$HOME/.local/share/formosa"
  bin="$HOME/.local/bin"
  link="$bin/formosa"
  if [ -e "$link" ] || [ -L "$link" ]; then
    case "$(readlink "$link" || true)" in
      "$root"/*/bin/formosa) ;;
      *) echo "Refusing to replace existing $link" >&2; exit 1 ;;
    esac
  fi

  mkdir -p "$root" "$bin"
  work=$(mktemp -d "$root/.install.XXXXXXXX")
  trap 'rm -rf "$work"' EXIT
  cd "$work"
  curl -fsSL "$base/$archive.sha256" -o checksum
  curl -fsSL "$base/$archive" -o "$archive"
  actual=$(shasum -a 256 "$archive")
  if [ "$actual" != "$(cat checksum)" ]; then
    echo "SHA-256 verification failed for $archive" >&2
    exit 1
  fi

  # Leave damaged copies untouched and switch the link only after validating the replacement.
  release="$root/${actual%% *}"
  dest="$release"
  attempt=0
  while [ -d "$dest" ] && ! complete_install "$dest"; do
    attempt=$((attempt + 1))
    dest="$release.$attempt"
  done
  if [ ! -d "$dest" ]; then
    tar -xzf "$archive"
    if ! complete_install formosa; then
      echo "Incomplete Formosa archive. Expected the compiler and bundled Z3." >&2
      exit 1
    fi
    mv formosa "$dest"
  fi
  ln -s "$dest/bin/formosa" formosa-link
  mv -f formosa-link "$link"
  echo "Installed $link"
  case ":$PATH:" in
    *":$bin:"*) ;;
    *) echo 'Add this line to your shell profile and run it in your current shell'
       echo 'export PATH="$HOME/.local/bin:$PATH"' ;;
  esac
}

install_formosa "$@"
