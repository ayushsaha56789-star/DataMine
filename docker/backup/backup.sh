#!/bin/sh
# DataMine's backups in Docker, run by the backup service of compose.yml (the postgres image: pg_dump, pg_restore).
# A backup is a folder in /backups (./backups, or DATAMINE_BACKUP_DIR): the four databases of platform-db, the
# installation's key file, and a note. The newest DATAMINE_BACKUP_KEEP are kept. What DataMine's clean-ups archived
# is collected in /backups/archive as well.
#
#   docker compose exec backup sh /datamine/backup.sh now             a backup now
#   docker compose exec backup sh /datamine/backup.sh list            the backups there are
#   docker compose exec backup sh /datamine/backup.sh restore <name>  put one back ('latest': the newest);
#                                                                     DataMine's services stopped first
#   (the service runs "schedule": a backup each day at DATAMINE_BACKUP_AT, or none with off)
set -eu

DATABASES="datamine_auth datamine_connections datamine_schema datamine_migrations"
BACKUPS=/backups
KEYS=/keys
ARCHIVE=/archive
KEEP="${DATAMINE_BACKUP_KEEP:-7}"
AT="${DATAMINE_BACKUP_AT:-02:30}"

log() { echo "$(date '+%Y-%m-%d %H:%M:%S') $*"; }
fail() {
  log "$*" >&2
  exit 1
}

# Files belong to whoever owns the backup folder (on Linux, the person who cloned DataMine), not to root.
give_away() { chown -R "$(stat -c '%u:%g' "$BACKUPS")" "$@" 2>/dev/null || true; }

case "$KEEP" in '' | *[!0-9]* | 0) fail "DATAMINE_BACKUP_KEEP is '$KEEP': write how many backups to keep, 1 or more" ;; esac
[ -d "$BACKUPS" ] && [ -w "$BACKUPS" ] || fail "The backup folder ($BACKUPS) is missing or cannot be written"

backup() {
  name="datamine-$(date +%Y%m%d-%H%M%S)"
  part="$BACKUPS/.$name.part"
  umask 077
  rm -rf "$part"
  mkdir -p "$part"
  for db in $DATABASES; do
    pg_dump --format=custom --dbname="$db" --file="$part/$db.dump" || {
      rm -rf "$part"
      fail "pg_dump of $db failed: no backup was made"
    }
  done
  if [ -f "$KEYS/datamine.keys" ]; then
    cp "$KEYS/datamine.keys" "$part/datamine.keys"
    # whose it is (the services' user): a restore into a new key volume gives it back to them
    stat -c '%u:%g' "$KEYS/datamine.keys" >"$part/keys.owner"
    keys="the installation's key file (datamine.keys)"
  else
    keys="no key file: the keys come from the environment; keep them with this backup"
  fi
  {
    echo "DataMine backup $name, made $(date '+%Y-%m-%d %H:%M:%S %Z') by the backup service of compose.yml."
    echo "Databases (pg_dump, custom format): $DATABASES."
    echo "Keys: $keys."
    echo "Restore: docs/SETUP.md, Backups and restore."
  } >"$part/README.txt"
  mv "$part" "$BACKUPS/$name"
  give_away "$BACKUPS/$name"
  if [ -d "$ARCHIVE" ] && [ -n "$(ls -A "$ARCHIVE" 2>/dev/null)" ]; then
    # each archive file once: they never change after a clean-up wrote them
    (cd "$ARCHIVE" && find . -type f) | while IFS= read -r file; do
      [ -e "$BACKUPS/archive/$file" ] && continue
      mkdir -p "$(dirname "$BACKUPS/archive/$file")"
      cp -p "$ARCHIVE/$file" "$BACKUPS/archive/$file"
    done
    give_away "$BACKUPS/archive"
  fi
  # the oldest beyond the newest KEEP go (a glob, oldest first: the names sort by time)
  count=0
  for dir in "$BACKUPS"/datamine-*; do [ -d "$dir" ] && count=$((count + 1)); done
  for dir in "$BACKUPS"/datamine-*; do
    [ "$count" -gt "$KEEP" ] || break
    [ -d "$dir" ] || continue
    rm -rf -- "$dir"
    count=$((count - 1))
    log "removed the old backup $(basename "$dir")"
  done
  log "backup $name made: $(du -sh "$BACKUPS/$name" | cut -f1)"
}

newest() {
  last=""
  for dir in "$BACKUPS"/datamine-*; do [ -d "$dir" ] && last="$dir"; done
  echo "$last"
}

restore() {
  name="${1:-}"
  [ -n "$name" ] || fail "Which backup? restore <name>, or restore latest (list shows them)"
  if [ "$name" = latest ]; then
    dir="$(newest)"
    [ -n "$dir" ] || fail "There is no backup in $BACKUPS"
  else
    dir="$BACKUPS/$(basename "$name")"
  fi
  [ -d "$dir" ] || fail "There is no backup $name in $BACKUPS"
  for db in $DATABASES; do
    [ -f "$dir/$db.dump" ] || fail "$(basename "$dir") has no $db.dump: it is not a whole backup"
  done
  busy="$(psql --dbname=postgres --tuples-only --no-align --command \
    "select count(*) from pg_stat_activity where datname like 'datamine\_%' and pid <> pg_backend_pid()")"
  [ "$busy" = 0 ] || fail "DataMine's services are using the databases ($busy connections). Stop them first:
  docker compose stop ui api-gateway auth-service connection-service schema-service migration-service"
  log "restoring $(basename "$dir")"
  for db in $DATABASES; do
    # a clean database: tables a later version added must not stay behind
    dropdb --if-exists "$db"
    createdb --owner="$PGUSER" "$db"
    pg_restore --no-owner --exit-on-error --dbname="$db" "$dir/$db.dump" || fail "pg_restore of $db failed"
    log "  $db restored"
  done
  if [ -f "$dir/datamine.keys" ]; then
    owner="$(stat -c '%u:%g' "$KEYS")"
    if [ "${owner%%:*}" = 0 ]; then
      # A new key volume (a new machine, or after docker compose down -v) that the services have not used yet: root's.
      # It becomes the services' user's, as the key file was when the backup was made.
      owner="$(cat "$dir/keys.owner" 2>/dev/null || true)"
      case "$owner" in
        *[!0-9:]* | *:*:* | *: | 0*) owner="" ;;
        [1-9]*:[0-9]*) ;;
        *) owner="" ;;
      esac
      [ -n "$owner" ] || fail "The key volume is new and $(basename "$dir") does not say whose the key file was. Start
  DataMine once (docker compose up -d --wait), stop its services, then restore again."
      chown "$owner" "$KEYS"
      chmod 700 "$KEYS"
    fi
    cp "$dir/datamine.keys" "$KEYS/.datamine.keys.restore"
    chown "$owner" "$KEYS/.datamine.keys.restore"
    chmod 600 "$KEYS/.datamine.keys.restore"
    mv -f "$KEYS/.datamine.keys.restore" "$KEYS/datamine.keys"
    log "  the key file restored"
  else
    log "  the backup has no key file: start DataMine with the keys it was made with"
  fi
  log "restored $(basename "$dir"). Start DataMine: docker compose up -d"
}

schedule() {
  case "$AT" in
    off | OFF | never)
      log "no backups by schedule (DATAMINE_BACKUP_AT=off); 'now' makes one"
      trap 'exit 0' TERM INT
      while :; do
        sleep 86400 &
        wait $! || true
      done
      ;;
  esac
  # HH:MM, 00:00 to 23:59 (BusyBox's date would take 25:99 and roll it over)
  case "$AT" in
    [01][0-9]:[0-5][0-9] | 2[0-3]:[0-5][0-9]) ;;
    [0-9]:[0-5][0-9]) AT="0$AT" ;;
    *) fail "DATAMINE_BACKUP_AT is '$AT': write a time of day such as 02:30, or off" ;;
  esac
  log "a backup each day at $AT ($(date +%Z)), the newest $KEEP kept"
  trap 'exit 0' TERM INT
  while :; do
    now="$(date +%s)"
    next="$(date -d "$(date +%Y-%m-%d) $AT" +%s)"
    [ "$next" -gt "$now" ] || next=$((next + 86400))
    sleep $((next - now)) &
    wait $! || true
    (backup) || log "the backup failed; the next one is tomorrow"
  done
}

case "${1:-}" in
  now) backup ;;
  list)
    found=0
    for dir in "$BACKUPS"/datamine-*; do
      [ -d "$dir" ] || continue
      echo "$(basename "$dir")  $(du -sh "$dir" | cut -f1)"
      found=1
    done
    [ "$found" = 1 ] || echo "no backups in $BACKUPS yet"
    ;;
  restore) restore "${2:-}" ;;
  schedule) schedule ;;
  *) fail "usage: backup.sh now | list | restore <name|latest> | schedule" ;;
esac
