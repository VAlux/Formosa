#!/bin/sh
# Install the latest release, or pass a release asset directory URL for an offline mirror.
set -eu

install_formosa() {
  case "$(uname -s)-$(uname -m)" in
    Darwin-arm64) target=darwin-arm64 ;;
    *) echo "Formosa currently ships for Apple Silicon Macs only. Use a native arm64 shell." >&2; exit 1 ;;
  esac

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

  dest="$root/${actual%% *}"
  if [ ! -d "$dest" ]; then
    tar -xzf "$archive"
    test -x formosa/bin/formosa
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
