#!/usr/bin/env bash
# Show what is running: each service and the UI, its process, port and health.
set -uo pipefail
source "$(dirname "$0")/lib.sh"
load_env_file

row() { printf '  %-20s %-7s %-9s %s\n' "$@"; }

title "DataMine status"
row "COMPONENT" "PORT" "PID" "STATE"
for entry in "${SERVICES[@]}"; do
  name="$(svc_name "$entry")" port="$(svc_port "$entry")"
  pid="$(running_pid "$name")" || pid="-"
  if is_healthy "$port"; then
    state="${C_OK}UP${C_0}"
    [ "$pid" = "-" ] && state="$state ${C_DIM}(not started by these scripts)${C_0}"
  elif [ "$pid" != "-" ]; then
    state="${C_WARN}starting or unhealthy${C_0} ${C_DIM}(.runtime/logs/$name.log)${C_0}"
  elif port_in_use "$port"; then
    state="${C_WARN}port used by another program${C_0}"
  else
    state="${C_DIM}stopped${C_0}"
  fi
  row "$name" "$port" "$pid" "$state"
done

pid="$(running_pid ui)" || pid="-"
if http_get "$(ui_url)/" >/dev/null || http_get "http://localhost:$UI_PORT/" >/dev/null; then
  state="${C_OK}UP${C_0}  $(ui_url)"
elif [ "$pid" != "-" ]; then
  state="${C_WARN}starting${C_0} ${C_DIM}(.runtime/logs/ui.log)${C_0}"
else
  state="${C_DIM}stopped${C_0}"
fi
row "ui" "$UI_PORT" "$pid" "$state"

if is_healthy 8080; then
  echo
  info "Through the gateway: GET http://localhost:8080/api/system/health shows every service (needs a token)."
fi
