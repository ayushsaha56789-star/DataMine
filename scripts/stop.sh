#!/usr/bin/env bash
# Stop what scripts/start.sh started (the UI first, then the services in reverse order).
# Only processes recorded in .runtime/pids are stopped, and only while their command line is still DataMine's.
set -euo pipefail
source "$(dirname "$0")/lib.sh"

stop_one() {
  local name="$1" pid waited=0
  if ! pid="$(running_pid "$name")"; then
    rm -f "$PIDS/$name.pid"
    return 0
  fi
  kill "$pid" 2>/dev/null || true
  while kill -0 "$pid" 2>/dev/null; do
    if [ "$waited" -ge 30 ]; then
      warn "$name did not stop within 30s; forcing it (pid $pid)"
      kill -9 "$pid" 2>/dev/null || true
      break
    fi
    sleep 1
    waited=$((waited + 1))
  done
  rm -f "$PIDS/$name.pid"
  ok "$name stopped"
}

title "Stopping DataMine"
stop_one ui
for ((i = ${#SERVICES[@]} - 1; i >= 0; i--)); do
  stop_one "$(svc_name "${SERVICES[$i]}")"
done
info "Data is kept in ${RUNTIME}/data; scripts/start.sh starts again where you left off."
