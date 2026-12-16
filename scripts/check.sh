#!/usr/bin/env bash
# Check this machine before building or starting DataMine: tools, versions, free ports, disk and memory.
# Exits with 1 when something required is missing; optional tools only produce warnings.
set -uo pipefail
source "$(dirname "$0")/lib.sh"
problems=0

title "Required"
jm="$(java_major)"
if [ "$jm" -ge 21 ]; then
  ok "Java $jm  ${C_DIM}$(command -v java)${C_0}"
else
  err "Java 21 or later is needed (found: ${jm/#0/none}). Install a JDK 21, e.g. https://adoptium.net, and put it on PATH."
  problems=1
fi
info "Maven is not needed: backend/mvnw downloads it on the first build."

title "UI"
if [ -z "$(node_version)" ]; then
  warn "Node.js not found: install Node.js 24 LTS to build and serve the UI (https://nodejs.org)."
elif node_can_build_ui; then
  ok "Node.js $(node --version)  ${C_DIM}(builds and serves the UI)${C_0}"
else
  warn "Node.js $(node --version) can serve a built UI but cannot build it: Angular 22 needs 22.22+, 24.15+ or 26+."
fi
command -v npm >/dev/null 2>&1 && ok "npm $(npm --version 2>/dev/null)" || warn "npm not found (comes with Node.js)"

title "Optional"
if command -v docker >/dev/null 2>&1; then
  if docker info >/dev/null 2>&1; then
    ok "Docker $(docker version --format '{{.Server.Version}}' 2>/dev/null), daemon reachable"
  else
    warn "Docker is installed but this user cannot reach the daemon."
    info "Linux: sudo usermod -aG docker \$USER, then sign out and in again (or start Docker Desktop)."
  fi
  if docker compose version >/dev/null 2>&1; then
    ok "$(docker compose version 2>/dev/null | head -n 1)"
  else
    warn "Docker Compose v2 (docker compose) not found"
  fi
else
  info "Docker not found: only needed for compose.yml (whole platform) and compose.samples.yml (sample databases)."
fi
pg_bin="$(command -v pg_ctl 2>/dev/null || ls -d /usr/lib/postgresql/*/bin/pg_ctl /opt/homebrew/opt/postgresql@*/bin/pg_ctl \
  /usr/local/opt/postgresql@*/bin/pg_ctl \
  /Applications/Postgres.app/Contents/Versions/latest/bin/pg_ctl 2>/dev/null | { sort -V 2>/dev/null || sort; } | tail -n 1)"
if [ -n "$pg_bin" ]; then
  ok "PostgreSQL server programs  ${C_DIM}$(dirname "$pg_bin") (scripts/sample-pg.sh can run a sample database)${C_0}"
else
  info "PostgreSQL server programs not found: scripts/sample-pg.sh needs them (or use compose.samples.yml)."
fi
chrome="${CHROME_PATH:-$(command -v google-chrome chromium chromium-browser 2>/dev/null | head -n 1)}"
[ -z "$chrome" ] && [ -x "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" ] && chrome="Google Chrome.app"
if [ -n "$chrome" ]; then ok "Chrome  ${C_DIM}$chrome (browser tests in tests/)${C_0}"; else info "Chrome not found: only the browser tests in tests/ need it."; fi

title "Ports"
busy=()
for entry in "${SERVICES[@]}" "ui:$UI_PORT:-"; do
  name="$(svc_name "$entry")" port="$(svc_port "$entry")"
  if port_in_use "$port"; then
    if running_pid "$name" >/dev/null; then busy+=("$port ($name, DataMine)"); else busy+=("$port (another program)"); fi
  fi
done
if [ ${#busy[@]} -eq 0 ]; then
  ok "8761, 8080-8084 and $UI_PORT are free"
else
  for b in "${busy[@]}"; do
    case "$b" in
      *DataMine*) info "in use by DataMine: $b" ;;
      *) warn "port in use: $b" ;;
    esac
  done
fi

title "Disk and memory"
free_mb="$(df -Pk "$ROOT" | awk 'NR == 2 { print int($4 / 1024) }')"
if [ "${free_mb:-0}" -ge 2048 ]; then
  ok "${free_mb} MB free where the repository is"
else
  warn "${free_mb} MB free where the repository is: a first build needs about 1.5 GB (Maven files in ~/.m2, node_modules, jars)."
fi
if [ -r /proc/meminfo ]; then
  mem_mb="$(awk '/MemTotal/ { print int($2 / 1024) }' /proc/meminfo)"
else
  mem_mb="$(($(sysctl -n hw.memsize 2>/dev/null || echo 0) / 1048576))"
fi
if [ "${mem_mb:-0}" -ge 6000 ]; then
  ok "${mem_mb} MB memory (the six services need about 2 GB)"
else
  warn "${mem_mb} MB memory: the six services need about 2 GB; close other programs if starting is slow."
fi

echo
if [ "$problems" = 0 ]; then
  ok "Ready. Next: scripts/start.sh"
else
  err "Fix the problems above first."
fi
exit "$problems"
