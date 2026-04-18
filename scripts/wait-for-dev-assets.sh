#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"

required_files=(
  "$repo_root/electron/generated/dev/shell/main.js"
  "$repo_root/electron/generated/dev/preload/main.js"
  "$repo_root/target/scala-3.8.2/metals-media-player-fastopt/main.js"
)

while true; do
  all_ready=1
  for file in "${required_files[@]}"; do
    if [[ ! -f "$file" ]]; then
      all_ready=0
      break
    fi
  done

  if [[ $all_ready -eq 1 ]]; then
    exit 0
  fi

  sleep 0.2
done
