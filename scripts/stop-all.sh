#!/usr/bin/env bash
#
# Stops whatever ./scripts/start-all.sh started.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LOG_DIR="${LOG_DIR:-$REPO_ROOT/.run}"

for name in orchestrator bank; do
  pid_file="$LOG_DIR/$name.pid"
  if [[ -f "$pid_file" ]]; then
    pid="$(cat "$pid_file")"
    if kill -0 "$pid" 2>/dev/null; then
      echo "Stopping $name (pid $pid)"
      kill "$pid" 2>/dev/null || true
    else
      echo "$name (pid $pid) was not running"
    fi
    rm -f "$pid_file"
  else
    echo "No pid file for $name"
  fi
done

echo "Done."
