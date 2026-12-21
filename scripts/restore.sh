#!/usr/bin/env bash
# Puts back a backup made by scripts/backup.sh, with DataMine stopped: its four databases and its key file replace
# those in the data folder. What was there is moved aside first, to <data folder>/before-restore-<date>-<time>, and
# is never deleted. Then start DataMine: each service brings a database from an older version up to date.
#
#   scripts/restore.sh backups/datamine-20261221-023000
#   scripts/restore.sh latest           the newest backup in backups/ (DATAMINE_BACKUP_DIR)
#
# Docker's backups are restored by the backup service (docs/SETUP.md, Backups and restore).
set -euo pipefail
source "$(dirname "$0")/lib.sh"

load_env_file
DATA="${DATAMINE_DATA_DIR:-$RUNTIME/data}"
BACKUPS="$(backup_dir)"

case "${1:-}" in
  "") die "Which backup? scripts/restore.sh <folder>, or latest (scripts/backup.sh --list shows them)" ;;
  -h | --help)
    sed -n '2,9p' "$0" | sed 's/^# \{0,1\}//'
    exit 0
    ;;
  latest)
    from=""
    for dir in "$BACKUPS"/datamine-*; do [ -d "$dir" ] && from="$dir"; done
    [ -n "$from" ] || die "There is no backup in $BACKUPS"
    ;;
  *) from="${1%/}" ;;
esac
[ -d "$from" ] || die "There is no folder $from"
for spec in "${DATA_SERVICES[@]}"; do
  db="${spec#*:}"
  [ -f "$from/$db.mv.db" ] || die "$from has no $db.mv.db: it is not a backup made by scripts/backup.sh (Docker's backups are restored by its backup service)"
done

for spec in "${SERVICES[@]}"; do
  name="$(svc_name "$spec")"
  if running_pid "$name" >/dev/null || port_in_use "$(svc_port "$spec")"; then
    die "DataMine is running ($name on port $(svc_port "$spec")): stop it first with scripts/stop.sh"
  fi
done

title "Restoring $(basename "$from")"
umask 077
mkdir -p "$DATA"
keys="${DATAMINE_KEY_FILE:-$DATA/datamine.keys}"
# First the backup's files beside the current ones (.part): stopped while copying, nothing has changed yet
for spec in "${DATA_SERVICES[@]}"; do
  db="${spec#*:}"
  cp "$from/$db.mv.db" "$DATA/$db.mv.db.part"
done
if [ -f "$from/datamine.keys" ]; then
  mkdir -p "$(dirname "$keys")"
  cp "$from/datamine.keys" "$keys.part"
  chmod 600 "$keys.part"
fi

# Then what is there goes aside, and the copies take its place
aside="$DATA/before-restore-$(date +%Y%m%d-%H%M%S)"
mkdir -p "$aside"
moved=0
for spec in "${DATA_SERVICES[@]}"; do
  db="${spec#*:}"
  for file in "$DATA/$db.mv.db" "$DATA/$db.trace.db"; do
    if [ -e "$file" ]; then
      mv "$file" "$aside/"
      moved=1
    fi
  done
  mv "$DATA/$db.mv.db.part" "$DATA/$db.mv.db"
  ok "${spec%%:*}: $db.mv.db"
done
if [ -f "$keys.part" ]; then
  if [ -f "$keys" ]; then
    mv "$keys" "$aside/"
    moved=1
  fi
  mv "$keys.part" "$keys"
  ok "the key file ($keys)"
else
  warn "The backup has no key file: start DataMine with the keys it was made with (DATAMINE_*_KEY or their _FILE)."
fi

if [ "$moved" = 1 ]; then
  info "What was there before is in $aside"
else
  rmdir "$aside"
fi
ok "Restored. Start DataMine: scripts/start.sh"
