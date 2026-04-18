#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
plugins_root="$repo_root/player-plugins"

parallel=0
if [[ "${1:-}" == "--parallel" ]]; then
  parallel=1
  shift
fi

script_name="${1:-}"
if [[ -z "$script_name" ]]; then
  echo "usage: $0 [--parallel] <npm-script> [args...]" >&2
  exit 1
fi
shift || true

declare -a plugin_dirs=()
for plugin_dir in "$plugins_root"/*; do
  [[ -d "$plugin_dir" ]] || continue
  [[ -f "$plugin_dir/plugin.json" ]] || continue
  [[ -f "$plugin_dir/package.json" ]] || continue
  plugin_dirs+=("$plugin_dir")
done

if [[ ${#plugin_dirs[@]} -eq 0 ]]; then
  echo "No plugin package.json files found under $plugins_root"
  exit 0
fi

declare -a pids=()
for plugin_dir in "${plugin_dirs[@]}"; do
  echo "==> $(basename "$plugin_dir"): npm run $script_name"
  if [[ $parallel -eq 1 ]]; then
    npm --prefix "$plugin_dir" run "$script_name" -- "$@" &
    pids+=("$!")
  else
    npm --prefix "$plugin_dir" run "$script_name" -- "$@"
  fi
done

if [[ $parallel -eq 1 ]]; then
  status=0
  for pid in "${pids[@]}"; do
    if ! wait "$pid"; then
      status=1
    fi
  done
  exit "$status"
fi
