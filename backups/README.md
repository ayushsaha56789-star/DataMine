# Backups

DataMine's backups land here: one folder per backup, named `datamine-<date>-<time>`, the newest seven kept
(`DATAMINE_BACKUP_KEEP`). `archive/` collects what the nightly clean-ups removed from DataMine's databases (gzip
files of JSON lines). Git ignores everything here but this file.

* **With the scripts**: `scripts/backup.sh` (Windows: `.\scripts\backup.ps1`) while DataMine runs; each service
  copies its database without stopping. `scripts/restore.sh <folder>` (`.\scripts\restore.ps1 <folder>`) puts one
  back while DataMine is stopped.
* **With Docker**: the `backup` service of `compose.yml` makes one each night (`DATAMINE_BACKUP_AT`, 02:30) and
  `docker compose exec backup sh /datamine/backup.sh now` at once.

A backup holds the installation's key file, `datamine.keys`, besides the data: with it, saved database passwords
and webhooks can be read again; without it, they cannot. Keep backups where only you can read them, and copy them
off this computer. Everything else, and how to restore: [docs/SETUP.md](../docs/SETUP.md#backups-and-restore).
