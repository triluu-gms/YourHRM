#!/usr/bin/env bash
# NFR-SAAS-006 — restore drill: restores an archive of local-backup.sh into a NEW, throw-away PostgreSQL container,
# runs verify-restore.sql against it, measures the time to a usable database (RTO evidence) and writes a report.
# Never restores over a running database: the target is always a new container and a new volume.
#
#   YHRM_BACKUP_PASSPHRASE_FILE=... infra/backup/scripts/local-restore-drill.sh <archive.tar.gz.enc> [report-dir]
#
# Exit 0 = every check passed. YHRM_DRILL_KEEP=1 keeps the restored container (name printed) for inspection.
set -euo pipefail

archive="${1:?usage: local-restore-drill.sh <archive.tar.gz.enc> [report-dir]}"
reports="${2:-$(dirname "$archive")}"
pass="${YHRM_BACKUP_PASSPHRASE_FILE:?set YHRM_BACKUP_PASSPHRASE_FILE}"
image="${YHRM_DRILL_IMAGE:-postgres:17.11}"
superuser="${YHRM_BACKUP_SUPERUSER:-postgres}"
database="${YHRM_DRILL_DATABASE:-yhrm}"
rto_seconds="${YHRM_RTO_SECONDS:-14400}"   # 4 h shared tier (2 h Enterprise: 7200)
here="$(cd "$(dirname "$0")" && pwd)"
drill="yhrm-restore-drill-$(date -u +%Y%m%d%H%M%S)"
manifest="${archive%.tar.gz.enc}.json"

cleanup() {
  if [[ "${YHRM_DRILL_KEEP:-0}" != "1" ]]; then
    docker rm -f "$drill" >/dev/null 2>&1 || true
    docker volume rm "$drill" >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT

t0="$(date -u +%s)"
if [[ -r "$manifest" ]]; then
  expected="$(sed -n 's/.*"sha256": "\([0-9a-f]*\)".*/\1/p' "$manifest")"
  actual="$(sha256sum "$archive" | cut -d' ' -f1)"
  [[ "$expected" == "$actual" ]] || { echo "SHA-256 mismatch: archive $actual, manifest $expected" >&2; exit 3; }
  echo "checksum ok"
fi

docker volume create "$drill" >/dev/null
openssl enc -d -aes-256-cbc -pbkdf2 -iter 200000 -pass "file:$pass" -in "$archive" \
  | docker run --rm -i -v "$drill:/var/lib/postgresql/data" --entrypoint bash "$image" -c \
      'tar -xzf - -C /var/lib/postgresql/data && chown -R postgres:postgres /var/lib/postgresql/data && chmod 700 /var/lib/postgresql/data'
t1="$(date -u +%s)"

# the data directory exists, so the entrypoint skips initdb; backup_label makes PostgreSQL recover to consistency
docker run -d --name "$drill" -v "$drill:/var/lib/postgresql/data" -e TZ=UTC "$image" >/dev/null
for _ in $(seq 1 300); do
  if docker exec "$drill" pg_isready -U "$superuser" -d "$database" -q 2>/dev/null \
     && [[ "$(docker exec "$drill" psql -U "$superuser" -d "$database" -At -c 'select pg_is_in_recovery()' 2>/dev/null)" == "f" ]]; then
    break
  fi
  sleep 1
done
docker exec "$drill" pg_isready -U "$superuser" -d "$database" -q || { docker logs "$drill" | tail -30; exit 4; }
t2="$(date -u +%s)"

results="$(docker exec -i "$drill" psql -U "$superuser" -d "$database" -v ON_ERROR_STOP=1 -q -f - < "$here/verify-restore.sql")"
t3="$(date -u +%s)"
echo "$results" | sed 's/^/  /'
failed="$(echo "$results" | awk -F'|' '$2 == "f" { print $1 }' | paste -sd, -)"

total=$((t3 - t0))
status="PASSED"
[[ -z "$failed" ]] || status="FAILED"
(( total <= rto_seconds )) || status="FAILED"
mkdir -p "$reports"
report="$reports/restore-drill-$(date -u +%Y%m%dT%H%M%SZ).json"
{
  echo "{"
  echo "  \"format\": \"yhrm-restore-drill/1\","
  echo "  \"archive\": \"$(basename "$archive")\","
  echo "  \"image\": \"$image\","
  echo "  \"status\": \"$status\","
  echo "  \"seconds\": {\"decryptAndExtract\": $((t1 - t0)), \"startToReady\": $((t2 - t1)), \"verify\": $((t3 - t2)), \"total\": $total},"
  echo "  \"rtoSeconds\": $rto_seconds,"
  echo "  \"failedChecks\": \"$failed\","
  echo "  \"checks\": ["
  echo "$results" | awk -F'|' 'NF >= 2 { gsub(/"/, "\\\"", $3); printf "%s    {\"check\": \"%s\", \"ok\": %s, \"detail\": \"%s\"}", (n++ ? ",\n" : ""), $1, ($2 == "t" ? "true" : "false"), $3 } END { print "" }'
  echo "  ]"
  echo "}"
} > "$report"
echo "restore drill $status in $total s (RTO target $rto_seconds s): $report"
[[ "$status" == "PASSED" ]]
