#!/usr/bin/env bash
# NFR-SAAS-009: the dependency part of the CI security scan, runnable on a workstation.
#   scripts/ci/security-scan.sh            Gradle lockfiles (backend, Keycloak extensions) + OSV-Scanner + npm audit
# Needs: JAVA_HOME (JDK 25), node/npm, and osv-scanner on PATH (https://github.com/google/osv-scanner/releases).
# Accepted findings go to osv-scanner.toml at the repository root, each with a reason and an expiry (ignoreUntil).
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
init="$root/scripts/ci/gradle-lockfiles.init.gradle"
status=0

lock() {
  "$root/backend/gradlew" --quiet -p "$1" -I "$init" resolveAndLockAll --write-locks
}

echo "== Gradle lockfiles"
lock "$root/backend"
lock "$root/infra/keycloak-extensions"

echo "== OSV-Scanner"
mapfile -t lockfiles < <(find "$root/backend" "$root/infra/keycloak-extensions" -name gradle.lockfile -not -path '*/build/*')
args=()
for f in "${lockfiles[@]}"; do args+=(--lockfile "$f"); done
args+=(--lockfile "$root/frontend/package-lock.json")
osv-scanner scan --config "$root/osv-scanner.toml" "${args[@]}" || status=1

echo "== npm audit (runtime dependencies, high and critical)"
(cd "$root/frontend" && npm audit --omit=dev --audit-level=high) || status=1

# the lockfiles are scan input only
for f in "${lockfiles[@]}"; do rm -f "$f"; done
exit $status
