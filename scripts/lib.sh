# Shared helpers for the DataMine scripts (Linux and macOS). Sourced, not run.
# shellcheck shell=bash

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUNTIME="${DATAMINE_RUNTIME_DIR:-$ROOT/.runtime}"
LOGS="$RUNTIME/logs"
PIDS="$RUNTIME/pids"
UI_DIST="$ROOT/frontend/dist/datamine-ui/browser"
UI_PORT="${DATAMINE_UI_PORT:-4200}"
GATEWAY_URL="${DATAMINE_GATEWAY_URL:-http://127.0.0.1:8080}"

# name:port:heap, in start order (discovery first, the gateway last)
SERVICES=(
  "discovery-server:8761:192m"
  "auth-service:8081:256m"
  "connection-service:8082:256m"
  "schema-service:8083:256m"
  "migration-service:8084:512m"
  "api-gateway:8080:256m"
)

if [ -t 1 ] && [ -z "${NO_COLOR:-}" ]; then
  C_OK=$'\033[32m' C_WARN=$'\033[33m' C_ERR=$'\033[31m' C_DIM=$'\033[2m' C_B=$'\033[1m' C_0=$'\033[0m'
else
  C_OK='' C_WARN='' C_ERR='' C_DIM='' C_B='' C_0=''
fi
ok() { printf '  %s[ok]%s   %s\n' "$C_OK" "$C_0" "$*"; }
warn() { printf '  %s[warn]%s %s\n' "$C_WARN" "$C_0" "$*"; }
err() { printf '  %s[fail]%s %s\n' "$C_ERR" "$C_0" "$*" >&2; }
info() { printf '  %s%s%s\n' "$C_DIM" "$*" "$C_0"; }
title() { printf '\n%s%s%s\n' "$C_B" "$*" "$C_0"; }
die() {
  err "$*"
  exit 1
}

# Reads KEY=VALUE lines from .env in the repository root (the file Docker Compose reads too), without overriding
# variables that are already set in the environment.
load_env_file() {
  local file="$ROOT/.env" line key value
  [ -f "$file" ] || return 0
  while IFS= read -r line || [ -n "$line" ]; do
    line="${line%$'\r'}"
    [[ "$line" =~ ^[[:space:]]*(#|$) ]] && continue
    [[ "$line" =~ ^[[:space:]]*(export[[:space:]]+)?([A-Za-z_][A-Za-z0-9_]*)=(.*)$ ]] || continue
    key="${BASH_REMATCH[2]}"
    value="${BASH_REMATCH[3]}"
    value="${value#\"}" && value="${value%\"}"
    value="${value#\'}" && value="${value%\'}"
    # an empty value means "not set" (the service default applies), as in Docker Compose's ${NAME:-default}
    [ -n "$value" ] || continue
    [ -n "${!key+x}" ] || export "$key=$value"
  done <"$file"
}

# on, true, yes or 1, in any case
is_on() {
  case "$(printf '%s' "${1:-}" | tr '[:upper:]' '[:lower:]')" in
    on | true | yes | 1) return 0 ;;
    *) return 1 ;;
  esac
}

# The UI's address: HTTPS with DATAMINE_TLS=on (scripts/serve-ui.mjs).
ui_url() {
  if is_on "${DATAMINE_TLS:-}"; then echo "https://localhost:$UI_PORT"; else echo "http://localhost:$UI_PORT"; fi
}

# Where backups go (scripts/backup.sh, and the services, which write their copies there): backups/ in DataMine's
# folder, or DATAMINE_BACKUP_DIR (relative to DataMine's folder unless it starts with /).
backup_dir() {
  local dir="${DATAMINE_BACKUP_DIR:-$ROOT/backups}"
  case "$dir" in /*) ;; *) dir="$ROOT/$dir" ;; esac
  echo "$dir"
}

# The services that keep data: each has its own H2 database, named after it, in the data folder.
DATA_SERVICES=("auth-service:auth" "connection-service:connections" "schema-service:schema" "migration-service:migrations")

svc_name() { echo "${1%%:*}"; }
svc_port() {
  local rest="${1#*:}"
  echo "${rest%%:*}"
}
svc_heap() { echo "${1##*:}"; }

# The executable jar Maven built last for a service (empty when it is not built yet). The newest one: after an
# upgrade the previous version's jar is still in target/ (the build does not clean), and its name may sort first.
jar_for() {
  local f best=""
  for f in "$ROOT/backend/$1/target/$1"-*.jar; do
    [ -f "$f" ] || continue
    if [ -z "$best" ] || [ "$f" -nt "$best" ]; then best="$f"; fi
  done
  [ -n "$best" ] && echo "$best"
}

# Java major version (0 when Java is missing).
java_major() {
  command -v java >/dev/null 2>&1 || {
    echo 0
    return
  }
  java -version 2>&1 | awk -F'"' '/version/ { split($2, v, "."); print (v[1] == "1" ? v[2] : v[1]); exit }'
}

# Node.js version as "major minor" (empty when Node is missing).
node_version() {
  command -v node >/dev/null 2>&1 || return 0
  node -p 'process.versions.node.split(".").slice(0, 2).join(" ")' 2>/dev/null
}

# True when this Node.js can build the UI (Angular 22 needs 22.22+, 24.15+ or 26+).
node_can_build_ui() {
  local v major minor
  v="$(node_version)"
  [ -n "$v" ] || return 1
  read -r major minor <<<"$v"
  [ "$major" -ge 26 ] || { [ "$major" -eq 24 ] && [ "$minor" -ge 15 ]; } || { [ "$major" -eq 22 ] && [ "$minor" -ge 22 ]; }
}

# HTTP GET; prints the body. Uses curl or wget when present, plain bash otherwise.
# The scripts only ask this computer's own services, whose certificate may come from DataMine's own authority: it is
# not checked here (curl -k).
http_get() {
  local url="$1"
  if command -v curl >/dev/null 2>&1; then
    curl -fsSk --max-time 3 "$url" 2>/dev/null
  elif command -v wget >/dev/null 2>&1; then
    wget -qO- --no-check-certificate --timeout=3 "$url" 2>/dev/null
  elif [ "${url#https://}" != "$url" ]; then
    # no client for HTTPS: something answers on the port
    local hostport="${url#https://}"
    hostport="${hostport%%/*}"
    port_in_use "${hostport##*:}"
  else
    local hostport="${url#http://}" path
    path="/${hostport#*/}"
    hostport="${hostport%%/*}"
    exec 3<>"/dev/tcp/${hostport%:*}/${hostport#*:}" 2>/dev/null || return 1
    printf 'GET %s HTTP/1.0\r\nHost: %s\r\n\r\n' "$path" "$hostport" >&3
    sed '1,/^\r\{0,1\}$/d' <&3
    exec 3>&-
  fi
}

# True when a service answers its health endpoint with UP.
is_healthy() { http_get "http://localhost:$1/actuator/health" | grep -q '"UP"'; }

# True when something listens on a local TCP port.
port_in_use() { (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null; }

# Prints the pid from a pid file when that process is still alive and is ours (its command line names the
# component, or for the UI its server), so a pid reused by another program is never touched.
running_pid() {
  local name="$1" file="$PIDS/$1.pid" pid args
  [ -f "$file" ] || return 1
  pid="$(cat "$file" 2>/dev/null)"
  [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null || return 1
  args="$(ps -p "$pid" -o args= 2>/dev/null)"
  if [ "$name" = ui ]; then
    case "$args" in
      *serve-ui.mjs* | *ng.js*serve*) echo "$pid" ;;
      *) return 1 ;;
    esac
  else
    case "$args" in
      *"$name"*) echo "$pid" ;;
      *) return 1 ;;
    esac
  fi
}
