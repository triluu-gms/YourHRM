#!/usr/bin/env bash
# NFR-SAAS-006 — encrypted physical base backup of a PostgreSQL running in Docker (local stack, staging VMs without
# CloudNativePG). Production uses CloudNativePG + Barman Cloud (../cnpg/, runbook ../README.md); this script is the
# same idea on one host, and what the restore drill (local-restore-drill.sh) is tested with.
#
#   YHRM_BACKUP_PASSPHRASE_FILE=/run/secrets/backup-pass infra/backup/scripts/local-backup.sh [container] [out-dir]
#
#   container  the PostgreSQL container (default yhrm-postgres, infra/docker/docker-compose.yml)
#   out-dir    where the archive goes (default ./backups); copy it off the host (second site) afterwards
#
# Writes <out-dir>/yhrm-<UTC stamp>.tar.gz.enc (pg_basebackup -Ft -X fetch, gzip, AES-256 / PBKDF2 via openssl) and
# <same>.json (label, sizes, SHA-256, server version). Keeps YHRM_BACKUP_RETENTION_DAYS (default 35, D-05) of them.
# The passphrase comes from a file (never an argument: it would show in ps); it is the KEK of the backups, kept in the
# vault, never next to the archives.
set -euo pipefail

container="${1:-yhrm-postgres}"
out="${2:-./backups}"
pass="${YHRM_BACKUP_PASSPHRASE_FILE:?set YHRM_BACKUP_PASSPHRASE_FILE to a file holding the backup passphrase}"
retention="${YHRM_BACKUP_RETENTION_DAYS:-35}"
superuser="${YHRM_BACKUP_SUPERUSER:-postgres}"

[[ -r "$pass" ]] || { echo "passphrase file $pass not readable" >&2; exit 2; }
mkdir -p "$out"
stamp="$(date -u +%Y%m%dT%H%M%SZ)"
name="yhrm-$stamp"
archive="$out/$name.tar.gz.enc"
started="$(date -u +%s)"

version="$(docker exec "$container" psql -U "$superuser" -At -c 'show server_version')"
# -D - writes the base tar to stdout; -X fetch puts the WAL needed for consistency into it
docker exec "$container" pg_basebackup -U "$superuser" -D - -Ft -X fetch -z --checkpoint=fast --label="$name" \
  | openssl enc -aes-256-cbc -pbkdf2 -iter 200000 -salt -pass "file:$pass" -out "$archive.part"
mv "$archive.part" "$archive"
sha="$(sha256sum "$archive" | cut -d' ' -f1)"
size="$(stat -c %s "$archive")"
finished="$(date -u +%s)"

cat > "$out/$name.json" <<JSON
{
  "format": "yhrm-pg-basebackup/1",
  "label": "$name",
  "source": "$container",
  "serverVersion": "$version",
  "startedAt": "$(date -u -d "@$started" +%FT%TZ)",
  "finishedAt": "$(date -u -d "@$finished" +%FT%TZ)",
  "seconds": $((finished - started)),
  "file": "$(basename "$archive")",
  "bytes": $size,
  "sha256": "$sha",
  "cipher": "openssl enc -aes-256-cbc -pbkdf2 -iter 200000",
  "retentionDays": $retention
}
JSON
echo "backup $archive ($size bytes, sha256 $sha) in $((finished - started)) s"

# retention: archives older than the window go, with their manifest
find "$out" -maxdepth 1 -name 'yhrm-*.tar.gz.enc' -mtime +"$retention" -print -delete \
  | while read -r f; do rm -f "${f%.tar.gz.enc}.json"; echo "expired $f"; done
