#!/usr/bin/env bash
# A private PostgreSQL with the DataMine sample database, without Docker and without root: it uses the
# PostgreSQL server programs installed on this machine and keeps its files in .runtime/sample-pg.
#
#   scripts/sample-pg.sh start     create it on first use (with the sample data), then start it
#   scripts/sample-pg.sh reset     load the sample again (shop gets its rows back, warehouse is emptied)
#   scripts/sample-pg.sh stop | status | psql
#   scripts/sample-pg.sh destroy   stop it and delete its files
#
# In DataMine: PostgreSQL, host localhost, port 55432, database sample, user datamine, password DataMine2026.
# Schemas: shop (4 tables, 142,300 rows) and warehouse (empty target). See samples/README.md.
# Settings: SAMPLE_PG_PORT (55432), SAMPLE_PG_DIR (.runtime/sample-pg), PG_BIN (folder with pg_ctl),
# DATAMINE_SAMPLE_PASSWORD (DataMine2026).
set -euo pipefail
source "$(dirname "$0")/lib.sh"

PORT="${SAMPLE_PG_PORT:-55432}"
DIR="${SAMPLE_PG_DIR:-$RUNTIME/sample-pg}"
PASSWORD="${DATAMINE_SAMPLE_PASSWORD:-DataMine2026}"
SQL="$ROOT/samples/postgresql/init.sql"

find_pg_bin() {
  if [ -n "${PG_BIN:-}" ]; then
    echo "$PG_BIN"
    return
  fi
  local found
  found="$(command -v pg_ctl 2>/dev/null || true)"
  if [ -z "$found" ]; then
    found="$(ls -d /usr/lib/postgresql/*/bin/pg_ctl /usr/pgsql-*/bin/pg_ctl /opt/homebrew/opt/postgresql@*/bin/pg_ctl \
      /usr/local/opt/postgresql@*/bin/pg_ctl /Applications/Postgres.app/Contents/Versions/latest/bin/pg_ctl \
      2>/dev/null | { sort -V 2>/dev/null || sort; } | tail -n 1)"
  fi
  [ -n "$found" ] || die "PostgreSQL server programs (pg_ctl, initdb) not found. Install PostgreSQL 12+ (on a Mac: Postgres.app) or set PG_BIN; or use Docker: docker compose -f compose.samples.yml up -d postgres"
  dirname "$found"
}
BIN="$(find_pg_bin)"
export PGPASSWORD="$PASSWORD"
psql_sample() { "$BIN/psql" -h 127.0.0.1 -p "$PORT" -U datamine -X -q "$@"; }
is_running() { "$BIN/pg_ctl" -D "$DIR/data" status >/dev/null 2>&1; }

load_sample() {
  info "loading samples/postgresql/init.sql ..."
  if ! psql_sample -d sample -v ON_ERROR_STOP=1 -f "$SQL" >"$DIR/load.log" 2>&1; then
    cat "$DIR/load.log" >&2
    die "loading the sample failed"
  fi
  local counts
  counts="$(psql_sample -d sample -At -c "select (select count(*) from shop.customers) || ' customers, ' ||
      (select count(*) from shop.products) || ' products, ' || (select count(*) from shop.orders) || ' orders, ' ||
      (select count(*) from shop.order_items) || ' order lines'")"
  ok "sample loaded: $counts"
}

start() {
  if [ ! -f "$DIR/data/PG_VERSION" ]; then
    title "Creating the sample PostgreSQL in ${DIR#"$ROOT"/}"
    mkdir -p "$DIR"
    printf '%s\n' "$PASSWORD" >"$DIR/.pw"
    "$BIN/initdb" -D "$DIR/data" -U datamine --pwfile="$DIR/.pw" -E UTF8 --locale=C \
      --auth-local=scram-sha-256 --auth-host=scram-sha-256 >"$DIR/initdb.log" 2>&1 ||
      {
        cat "$DIR/initdb.log" >&2
        die "initdb failed"
      }
    rm -f "$DIR/.pw"
    fresh=1
  fi
  if is_running; then
    ok "sample PostgreSQL already running on port $PORT"
  else
    port_in_use "$PORT" && die "port $PORT is in use by another program; set SAMPLE_PG_PORT to another port"
    "$BIN/pg_ctl" -D "$DIR/data" -l "$DIR/server.log" -w -o "-p $PORT -c listen_addresses=localhost -c unix_socket_directories=''" start >/dev/null ||
      {
        tail -n 20 "$DIR/server.log" >&2
        die "PostgreSQL did not start"
      }
    ok "sample PostgreSQL running on port $PORT"
  fi
  if [ "${fresh:-0}" = 1 ]; then
    psql_sample -d postgres -c "CREATE DATABASE sample"
    load_sample
  fi
  echo
  info "In DataMine: PostgreSQL · host localhost · port $PORT · database sample · user datamine · password $PASSWORD"
  info "Schemas: shop (source, with data) and warehouse (empty target)."
}

case "${1:-}" in
  start) start ;;
  stop)
    if is_running; then
      "$BIN/pg_ctl" -D "$DIR/data" -m fast -w stop >/dev/null
      ok "sample PostgreSQL stopped"
    else
      info "not running"
    fi
    ;;
  reset)
    is_running || start
    load_sample
    ;;
  status)
    if is_running; then ok "running on port $PORT (${DIR#"$ROOT"/})"; else info "not running"; fi
    ;;
  psql)
    shift
    exec "$BIN/psql" -h 127.0.0.1 -p "$PORT" -U datamine -d sample "$@"
    ;;
  destroy)
    is_running && "$BIN/pg_ctl" -D "$DIR/data" -m fast -w stop >/dev/null
    rm -rf "$DIR"
    ok "sample PostgreSQL deleted"
    ;;
  *)
    sed -n '2,13p' "$0" | sed 's/^# \{0,1\}//'
    exit 1
    ;;
esac
