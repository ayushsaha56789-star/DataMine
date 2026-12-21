#!/usr/bin/env bash
# A backup of DataMine while it runs: each service copies its own H2 database (nothing stops, nobody waits), and the
# installation's key file goes beside them. Into backups/datamine-<date>-<time> (DATAMINE_BACKUP_DIR); the newest
# DATAMINE_BACKUP_KEEP (7) are kept. What the clean-ups archived is collected in backups/archive.
# Put one back with scripts/restore.sh. With Docker, the backup service of compose.yml makes them (docs/SETUP.md).
#
#   scripts/backup.sh            a backup now (DataMine running, started by scripts/start.sh)
#   scripts/backup.sh --list     the backups there are
#
# Each night, with cron (crontab -e):   30 2 * * * /path/to/DataMine/scripts/backup.sh >> /tmp/datamine-backup.log 2>&1
set -euo pipefail
source "$(dirname "$0")/lib.sh"

load_env_file
DATA="${DATAMINE_DATA_DIR:-$RUNTIME/data}"
BACKUPS="$(backup_dir)"
KEEP="${DATAMINE_BACKUP_KEEP:-7}"
case "$KEEP" in '' | *[!0-9]* | 0) die "DATAMINE_BACKUP_KEEP is '$KEEP': write how many backups to keep, 1 or more" ;; esac

list() {
  local dir found=0
  for dir in "$BACKUPS"/datamine-*; do
    [ -d "$dir" ] || continue
    echo "  $(basename "$dir")  $(du -sh "$dir" | cut -f1)"
    found=1
  done
  [ "$found" = 1 ] || info "No backups in $BACKUPS yet."
}

case "${1:-}" in
  --list | list)
    title "Backups in $BACKUPS"
    list
    exit 0
    ;;
  -h | --help)
    sed -n '2,11p' "$0" | sed 's/^# \{0,1\}//'
    exit 0
    ;;
  "") ;;
  *) die "Unknown option: $1 (see --help)" ;;
esac

# The key every service checks on /internal/... calls: the environment, its _FILE, or the key file.
internal_key() {
  if [ -n "${DATAMINE_INTERNAL_KEY:-}" ]; then
    printf '%s' "$DATAMINE_INTERNAL_KEY"
  elif [ -n "${DATAMINE_INTERNAL_KEY_FILE:-}" ]; then
    tr -d '\r\n' <"$DATAMINE_INTERNAL_KEY_FILE"
  else
    local file="${DATAMINE_KEY_FILE:-$DATA/datamine.keys}"
    [ -r "$file" ] || die "Cannot read the key file $file: is DataMine started from this folder?"
    sed -n 's/^internal-key=//p' "$file" | tr -d '\r' | head -n 1
  fi
}

# POST /internal/backup to one service; prints "<folder><TAB><file><TAB><bytes>".
ask() {
  DATAMINE_KEY="$KEY" node -e '
    // http, not fetch: any Node.js version
    const [port, name] = process.argv.slice(1);
    const req = require("http").request(
      { host: "127.0.0.1", port, method: "POST", path: `/internal/backup?name=${encodeURIComponent(name)}`,
        headers: { "X-Internal-Key": process.env.DATAMINE_KEY }, timeout: 600000 },
      (res) => {
        let text = "";
        res.setEncoding("utf8");
        res.on("data", (chunk) => (text += chunk));
        res.on("end", () => {
          let body = {};
          try { body = JSON.parse(text); } catch (e) {}
          if (res.statusCode !== 200) {
            console.error(`${res.statusCode} ${body.detail || text}`);
            process.exit(1);
          }
          console.log(`${body.folder}\t${body.file}\t${body.bytes}`);
        });
      });
    req.on("timeout", () => req.destroy(new Error("no answer within 10 minutes")));
    req.on("error", (e) => { console.error(e.code || e.message); process.exit(1); });
    req.end();
  ' "$1" "$2"
}

title "Backing up DataMine"
command -v node >/dev/null || die "Node.js is needed (as for scripts/start.sh)"
for spec in "${DATA_SERVICES[@]}"; do
  svc="${spec%%:*}"
  port="$(svc_port "$(printf '%s\n' "${SERVICES[@]}" | grep "^$svc:")")"
  is_healthy "$port" || die "$svc is not running on port $port: start DataMine (scripts/start.sh), or with DataMine stopped copy the folder $DATA"
done
KEY="$(internal_key)"
[ -n "$KEY" ] || die "No internal key found (DATAMINE_INTERNAL_KEY, its _FILE, or the key file)"

name="datamine-$(date +%Y%m%d-%H%M%S)"
folder=""
for spec in "${DATA_SERVICES[@]}"; do
  svc="${spec%%:*}"
  port="$(svc_port "$(printf '%s\n' "${SERVICES[@]}" | grep "^$svc:")")"
  answer="$(ask "$port" "$name" 2>&1)" || die "$svc could not make its copy: $answer"
  IFS=$'\t' read -r where file bytes <<<"$answer"
  folder="$where"
  ok "$svc: $file ($((bytes / 1024)) KB)"
done

umask 077
keys="${DATAMINE_KEY_FILE:-$DATA/datamine.keys}"
if [ -f "$keys" ]; then
  cp "$keys" "$folder/datamine.keys"
  chmod 600 "$folder/datamine.keys"
  ok "the key file (datamine.keys)"
  have_keys="the installation's key file (datamine.keys)"
else
  warn "No key file at $keys: the keys come from the environment. Keep them with this backup."
  have_keys="no key file: the keys came from the environment"
fi
{
  echo "DataMine backup $name, made $(date '+%Y-%m-%d %H:%M:%S %Z') by scripts/backup.sh while DataMine ran."
  echo "Databases (H2): auth.mv.db, connections.mv.db, schema.mv.db, migrations.mv.db."
  echo "Keys: $have_keys."
  echo "Restore: scripts/restore.sh $folder (docs/SETUP.md, Backups and restore)."
} >"$folder/README.txt"

archive="${DATAMINE_ARCHIVE_DIR:-$DATA/archive}"
backups="$(dirname "$folder")"
if [ -d "$archive" ] && [ -n "$(ls -A "$archive" 2>/dev/null)" ]; then
  # each archive file once: they never change after a clean-up wrote them
  (cd "$archive" && find . -type f) | while IFS= read -r file; do
    [ -e "$backups/archive/$file" ] && continue
    mkdir -p "$(dirname "$backups/archive/$file")"
    cp -p "$archive/$file" "$backups/archive/$file"
  done
  ok "the archive of removed records, in $backups/archive"
fi

# the newest KEEP stay (a glob, oldest first: the names sort by time; never parsed output, paths may have spaces)
all=()
for dir in "$backups"/datamine-*; do
  [ -d "$dir" ] && all+=("$dir")
done
for ((i = 0; i < ${#all[@]} - KEEP; i++)); do
  rm -rf -- "${all[$i]}"
  info "removed the old backup $(basename "${all[$i]}")"
done

ok "Backup made: $folder ($(du -sh "$folder" | cut -f1))"
info "Put it back with: scripts/restore.sh $folder"
