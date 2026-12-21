#!/usr/bin/env bash
# Start DataMine on this machine: the six services and the UI, in the background.
#
#   scripts/start.sh               build what is missing, start everything, open http://localhost:4200
#   scripts/start.sh --no-ui       backend only (the API gateway on http://localhost:8080)
#   scripts/start.sh --dev-ui      UI with live reload (npm start) instead of the built bundle
#   scripts/start.sh --build       build again first (backend and UI)
#
# Logs: .runtime/logs   process ids: .runtime/pids   data (H2 files): .runtime/data
# Settings come from the environment or from a .env file in the repository root (see .env.example).
# Stop with scripts/stop.sh, check with scripts/status.sh.
set -euo pipefail
source "$(dirname "$0")/lib.sh"

with_ui=1 dev_ui=0 rebuild=0
for arg in "$@"; do
  case "$arg" in
    --no-ui) with_ui=0 ;;
    --dev-ui) dev_ui=1 ;;
    --build) rebuild=1 ;;
    -h | --help)
      sed -n '2,12p' "$0" | sed 's/^# \{0,1\}//'
      exit 0
      ;;
    *) die "Unknown option: $arg (see --help)" ;;
  esac
done

load_env_file
mkdir -p "$LOGS" "$PIDS" "$RUNTIME/data"
export DATAMINE_DATA_DIR="${DATAMINE_DATA_DIR:-$RUNTIME/data}"
# where each service copies its database when scripts/backup.sh asks
DATAMINE_BACKUP_DIR="$(backup_dir)"
export DATAMINE_BACKUP_DIR

# Encryption in transit (docs/SETUP.md): DATAMINE_TLS=on makes the UI's address HTTPS. The services all run on this
# computer and talk to each other over its loopback interface, which no network reaches: no TLS between them here.
if is_on "${DATAMINE_INTERNAL_TLS:-}"; then
  warn "DATAMINE_INTERNAL_TLS is for Docker, where the services talk over a network: not used by these scripts."
fi
export DATAMINE_INTERNAL_TLS=off
UI_URL="$(ui_url)"
if [ "$dev_ui" = 1 ] && is_on "${DATAMINE_TLS:-}"; then
  warn "--dev-ui serves the UI over HTTP: DATAMINE_TLS=on applies to the built UI."
  UI_URL="http://localhost:$UI_PORT"
fi

title "DataMine"
[ "$(java_major)" -ge 21 ] || die "Java 21 or later is needed (found: $(java_major)). Run scripts/check.sh."

# ---- build what is missing
missing=0
for entry in "${SERVICES[@]}"; do jar_for "$(svc_name "$entry")" >/dev/null || missing=1; done
if [ "$rebuild" = 1 ] || [ "$missing" = 1 ]; then
  info "building the backend (first start, or --build) ..."
  "$ROOT/scripts/build.sh" --backend
fi
if [ "$with_ui" = 1 ] && [ "$dev_ui" = 0 ] && { [ "$rebuild" = 1 ] || [ ! -f "$UI_DIST/index.html" ]; }; then
  if node_can_build_ui; then
    info "building the UI ..."
    "$ROOT/scripts/build.sh" --ui
  else
    warn "the UI is not built and this Node.js ($(node --version 2>/dev/null || echo none)) cannot build it (needs 22.22+ or 24.15+)."
    warn "starting the backend only; install Node.js 24 and run scripts/build.sh --ui, or try the demo: cd frontend && npm run start:mock"
    with_ui=0
  fi
fi

# ---- start one service in the background
start_service() {
  local name="$1" port="$2" heap="$3" jar pid
  if pid="$(running_pid "$name")"; then
    ok "$name already running (pid $pid)"
    return 0
  fi
  if port_in_use "$port"; then
    die "$name: port $port is already in use by another program. Stop it, or run scripts/status.sh."
  fi
  jar="$(jar_for "$name")"
  local opts=(-Xmx"$heap" -Xss512k -XX:+UseSerialGC)
  [ "$name" = migration-service ] || opts+=(-XX:TieredStopAtLevel=1)
  # shellcheck disable=SC2206 # DATAMINE_JAVA_OPTS is a list of options on purpose
  [ -n "${DATAMINE_JAVA_OPTS:-}" ] && opts+=($DATAMINE_JAVA_OPTS)
  (cd "$RUNTIME" && exec nohup java "${opts[@]}" -jar "$jar" >"$LOGS/$name.log" 2>&1 </dev/null) &
  echo $! >"$PIDS/$name.pid"
  info "$name starting (pid $!, log ${LOGS#"$ROOT"/}/$name.log)"
}

# ---- wait until a service is healthy (or has died)
wait_healthy() {
  local name="$1" port="$2" limit="${3:-180}" waited=0
  while ! is_healthy "$port"; do
    if ! running_pid "$name" >/dev/null; then
      err "$name stopped while starting. Last lines of its log:"
      tail -n 25 "$LOGS/$name.log" >&2 || true
      exit 1
    fi
    [ "$waited" -ge "$limit" ] && die "$name is not healthy after ${limit}s (see $LOGS/$name.log)"
    sleep 2
    waited=$((waited + 2))
  done
  ok "$name  http://localhost:$port  ${C_DIM}(up after $((SECONDS - T0))s)${C_0}"
}

# ---- wait until the gateway can route: every service is UP in the registry and the gateway has fetched it
wait_routable() {
  local waited=0 up name code missing
  while :; do
    # names of the applications that have an instance with status UP
    up="$(http_get "http://localhost:8761/eureka/apps" | awk '
      /<application>/ { app = ""; next }
      app == "" && match($0, /<name>[^<]+<\/name>/) { app = substr($0, RSTART + 6, RLENGTH - 13); next }
      app != "" && /<status>UP<\/status>/ { print app }')"
    missing=""
    for entry in "${SERVICES[@]:1}"; do
      name="$(svc_name "$entry" | tr '[:lower:]' '[:upper:]')"
      case " $(echo $up) " in *" $name "*) ;; *) missing="$missing $name" ;; esac
    done
    if [ -z "$missing" ]; then
      # an empty sign-in reaches auth-service (400) once the gateway knows it; 503 means not yet
      code="$(curl -s -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' -d '{}' \
        "http://localhost:8080/api/auth/login" 2>/dev/null || echo skip)"
      case "$code" in 502 | 503 | 504) ;; *)
        sleep 10 # every service's copy of the registry is refreshed every 5 s and cached for 5 s
        break
        ;;
      esac
    fi
    [ "$waited" -ge 90 ] && die "the services did not register with discovery-server within 90s:${missing:- (gateway)}"
    sleep 2
    waited=$((waited + 2))
  done
  ok "all services registered; the gateway routes requests  ${C_DIM}($((SECONDS - T0))s)${C_0}"
}

title "Services"
T0=$SECONDS
discovery="${SERVICES[0]}"
start_service "$(svc_name "$discovery")" "$(svc_port "$discovery")" "$(svc_heap "$discovery")"
wait_healthy "$(svc_name "$discovery")" "$(svc_port "$discovery")"
for entry in "${SERVICES[@]:1}"; do
  start_service "$(svc_name "$entry")" "$(svc_port "$entry")" "$(svc_heap "$entry")"
done
for entry in "${SERVICES[@]:1}"; do
  wait_healthy "$(svc_name "$entry")" "$(svc_port "$entry")"
done
wait_routable

# ---- the UI
if [ "$with_ui" = 1 ]; then
  title "UI"
  if pid="$(running_pid ui)"; then
    ok "UI already running (pid $pid)"
  else
    port_in_use "$UI_PORT" && die "UI: port $UI_PORT is already in use. Set DATAMINE_UI_PORT to use another one."
    command -v node >/dev/null 2>&1 || die "Node.js is needed to serve the UI"
    if [ "$dev_ui" = 1 ]; then
      node_can_build_ui || die "--dev-ui needs Node.js 22.22+ or 24.15+"
      [ -d "$ROOT/frontend/node_modules" ] || (cd "$ROOT/frontend" && npm ci --no-audit --no-fund)
      (cd "$ROOT/frontend" && exec nohup node node_modules/@angular/cli/bin/ng.js serve --port "$UI_PORT" \
        >"$LOGS/ui.log" 2>&1 </dev/null) &
    else
      (exec nohup node "$ROOT/scripts/serve-ui.mjs" --root "$UI_DIST" --port "$UI_PORT" --api "$GATEWAY_URL" \
        >"$LOGS/ui.log" 2>&1 </dev/null) &
    fi
    echo $! >"$PIDS/ui.pid"
    waited=0
    until http_get "$UI_URL/" >/dev/null; do
      running_pid ui >/dev/null || {
        tail -n 25 "$LOGS/ui.log" >&2
        die "the UI stopped while starting"
      }
      [ "$waited" -ge 180 ] && die "the UI did not answer after 180s (see $LOGS/ui.log)"
      sleep 1
      waited=$((waited + 1))
    done
    ok "UI  $UI_URL  ${C_DIM}(${waited}s)${C_0}"
  fi
fi

title "Ready"
if [ -n "${DATAMINE_ADMIN_PASSWORD:-}" ]; then
  first="with DATAMINE_ADMIN_PASSWORD"
else
  first="with Admin@123, then choose your own"
fi
if [ "$with_ui" = 1 ]; then
  info "Open $UI_URL and sign in as admin (the first time $first)."
else
  info "API gateway: http://localhost:8080 (sign in as admin, the first time $first: docs/API.md)."
fi
info "Status: scripts/status.sh   Stop: scripts/stop.sh   Sample PostgreSQL: scripts/sample-pg.sh start"
