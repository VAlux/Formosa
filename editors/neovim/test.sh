#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
export XDG_DATA_HOME="$tmp/data" XDG_CONFIG_HOME="$tmp/config" XDG_STATE_HOME="$tmp/state"
export XDG_CACHE_HOME="$tmp/cache" NVIM_LOG_FILE="$tmp/nvim.log" NVIM_APPNAME=nvim
editors/neovim/install.sh
editors/neovim/install.sh update
nvim --headless -i NONE -n -c 'lua local ok, err = pcall(dofile, "editors/neovim/smoke.lua"); if not ok then print(err); vim.cmd.cquit() end' -c 'qa!'
editors/neovim/install.sh uninstall
test ! -e "$tmp/data/nvim/site/pack/formosa/start/formosa"
