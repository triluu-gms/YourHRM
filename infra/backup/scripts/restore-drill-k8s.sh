#!/usr/bin/env bash
# NFR-SAAS-006 — quarterly restore drill on Kubernetes (CloudNativePG): point-in-time recovery of the pool cluster's
# object store into a new, throw-away cluster, verify-restore.sql against it, timings (RTO) and the gap between the
# recovery target and the latest restored write (RPO) in a JSON report. Deletes the drill cluster at the end unless
# YHRM_DRILL_KEEP=1. Needs kubectl (context of the DR site), envsubst, and the env of cnpg/restore-drill-cluster.yaml:
#   YHRM_PG_CLUSTER YHRM_BACKUP_BUCKET YHRM_BACKUP_ENDPOINT YHRM_PG_STORAGE YHRM_PG_STORAGE_CLASS
#   YHRM_DRILL_NAMESPACE (default yhrm-drill)  YHRM_RECOVERY_TARGET (default: 15 minutes ago, UTC)
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
export YHRM_DRILL_NAMESPACE="${YHRM_DRILL_NAMESPACE:-yhrm-drill}"
export YHRM_DRILL_CLUSTER="yhrm-drill-$(date -u +%Y%m%d%H%M)"
export YHRM_RECOVERY_TARGET="${YHRM_RECOVERY_TARGET:-$(date -u -d '15 minutes ago' '+%F %T+00')}"
rto_seconds="${YHRM_RTO_SECONDS:-14400}"
reports="${1:-.}"
: "${YHRM_PG_CLUSTER:?}" "${YHRM_BACKUP_BUCKET:?}" "${YHRM_BACKUP_ENDPOINT:?}" "${YHRM_PG_STORAGE:?}" "${YHRM_PG_STORAGE_CLASS:?}"

cleanup() {
  [[ "${YHRM_DRILL_KEEP:-0}" == "1" ]] || kubectl -n "$YHRM_DRILL_NAMESPACE" delete cluster "$YHRM_DRILL_CLUSTER" --ignore-not-found --wait=false
}
trap cleanup EXIT

t0="$(date -u +%s)"
kubectl get namespace "$YHRM_DRILL_NAMESPACE" >/dev/null 2>&1 || kubectl create namespace "$YHRM_DRILL_NAMESPACE"
envsubst < "$here/../cnpg/restore-drill-cluster.yaml" | kubectl apply -f -
kubectl -n "$YHRM_DRILL_NAMESPACE" wait "cluster/$YHRM_DRILL_CLUSTER" --for=condition=Ready --timeout="${rto_seconds}s"
t1="$(date -u +%s)"
pod="$(kubectl -n "$YHRM_DRILL_NAMESPACE" get pods -l "cnpg.io/cluster=$YHRM_DRILL_CLUSTER,role=primary" -o name | head -1)"
results="$(kubectl -n "$YHRM_DRILL_NAMESPACE" exec -i "$pod" -c postgres -- psql -d yhrm -v ON_ERROR_STOP=1 -q -f - < "$here/verify-restore.sql")"
t2="$(date -u +%s)"
echo "$results" | sed 's/^/  /'
failed="$(echo "$results" | awk -F'|' '$2 == "f" { print $1 }' | paste -sd, -)"
latest="$(echo "$results" | awk -F'|' '$1 == "latest_audit_event" { print $3 }')"
status=PASSED
[[ -z "$failed" ]] || status=FAILED
(( t2 - t0 <= rto_seconds )) || status=FAILED
mkdir -p "$reports"
report="$reports/restore-drill-k8s-$(date -u +%Y%m%dT%H%M%SZ).json"
cat > "$report" <<JSON
{
  "format": "yhrm-restore-drill/1",
  "cluster": "$YHRM_PG_CLUSTER",
  "recoveryTarget": "$YHRM_RECOVERY_TARGET",
  "latestRestoredAuditEvent": "$latest",
  "status": "$status",
  "seconds": {"recoverToReady": $((t1 - t0)), "verify": $((t2 - t1)), "total": $((t2 - t0))},
  "rtoSeconds": $rto_seconds,
  "failedChecks": "$failed"
}
JSON
echo "restore drill $status: $report (RPO evidence: recovery target $YHRM_RECOVERY_TARGET vs latest restored audit event $latest)"
[[ "$status" == "PASSED" ]]
