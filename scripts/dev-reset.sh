#!/usr/bin/env bash
# Rebuilds the LOCAL development environment from scratch: fresh Docker volumes (all DDL reloaded, Keycloak realm
# re-imported), dev tenant seed, reference data and - optionally - the sample data set.
#
# DESTROYS the local Docker volumes yourhrm_pgdata and yourhrm_keycloak-data. Local development only. Steps:
#   1. docker compose down -v ; up -d  (infra/docker)       -> DDL 000..007 loaded, realm "yourhrm" imported
#   2. dev/seed-dev-tenant.sql   (owner = Keycloak user "admin")
#   3. dev/seed-sample-reference.sql (admin units, banks, code lists, number series)
#      + Keycloak SP-8 set-up: extension jar (infra/keycloak-extensions) built before 'up', realm configured after
#        (infra/docker/keycloak/configure-sp8.mjs: login flow with step-up, MFA by role, former-employee e-mail code)
#   4. with --sample-data: waits for the backend (SPRING_PROFILES_ACTIVE=dev, started by you) and runs
#      scripts/sample-data/seed.mjs
#
# Usage:
#   ./scripts/dev-reset.sh                        # asks for confirmation, resets DB + Keycloak
#   ./scripts/dev-reset.sh --force --sample-data
#
# Linux/macOS counterpart of scripts/dev-reset.ps1.
set -euo pipefail

force=0
sample_data=0
for arg in "$@"; do
    case "$arg" in
        -f|--force) force=1 ;;
        -s|--sample-data) sample_data=1 ;;
        -h|--help) sed -n '2,16p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) echo "Unknown option: $arg (use --force, --sample-data, --help)" >&2; exit 2 ;;
    esac
done

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
compose="$root/infra/docker/docker-compose.yml"
dev_res="$root/backend/src/app/src/main/resources/dev"
owner_identity='018f0000-0000-7000-8000-0000000000ad'   # Keycloak user "admin" (infra/docker/keycloak/realm-yourhrm.json)
pg_container='yhrm-postgres'

die() { echo "ERROR: $*" >&2; exit 1; }

if [[ $force -eq 0 ]]; then
    read -r -p 'This DELETES all local YourHRM data (Docker volumes pgdata, keycloak-data). Type yes to continue: ' answer
    [[ "$answer" == "yes" ]] || { echo 'Aborted.'; exit 1; }
fi

health_url='http://localhost:8080/actuator/health'
backend_up() { curl -fs -o /dev/null -m 3 "$health_url"; }
# The backend registers the permission catalogue and provisions the dev tenant only at start-up: one that keeps running
# across the reset answers health checks but 403s every non-Core call. Remember it, so step 4 waits for a restart.
backend_was_up=0
backend_up && backend_was_up=1

echo '== 1/4 Recreating Docker stack (DDL + Keycloak realm)'

# Preflight: a stopped daemon or missing group membership is the usual reason 'compose up' fails.
command -v docker >/dev/null 2>&1 || die 'docker CLI not found on PATH. Install Docker Engine (with the compose plugin) and re-run.'
command -v curl >/dev/null 2>&1 || die 'curl not found on PATH.'
if ! docker info >/dev/null 2>&1; then
    hint="$(docker info 2>&1 | grep -Ei 'ERROR|cannot connect|daemon|permission denied' | head -n 4 | sed 's/^/  /' || true)"
    die "Docker daemon not reachable. Start it (sudo systemctl start docker) or check that your user is in the 'docker' group, then re-run.
$hint"
fi

command -v node >/dev/null 2>&1 || die 'node not found on PATH (Node 22+ configures the Keycloak realm).'
echo '   building the Keycloak extensions (e-mail one-time code, login theme)...'
"$root/backend/gradlew" -q -p "$root/infra/keycloak-extensions" jar || die 'Keycloak extension build failed'

docker compose -f "$compose" down -v
if ! up="$(docker compose -f "$compose" up -d 2>&1)"; then
    die "docker compose up failed:

$up"
fi
[[ -n "$up" ]] && echo "$up"

echo '   waiting for the DDL load...'
deadline=$(( $(date +%s) + 300 ))
while :; do
    sleep 3
    log="$(docker logs "$pg_container" 2>&1 || true)"
    if grep -q 'ERROR:' <<<"$log"; then die "DDL load failed:
$log"; fi
    grep -q '\[yourhrm\] DDL loaded' <<<"$log" && break
    (( $(date +%s) > deadline )) && die 'Timed out waiting for the DDL load'
done
# initdb restarts the server once after the scripts: wait until it accepts connections again
until docker exec "$pg_container" pg_isready -U postgres -d yhrm >/dev/null 2>&1; do sleep 2; done

run_psql() {
    local file="$1"; shift
    local name; name="$(basename "$file")"
    docker cp "$file" "$pg_container:/tmp/$name" >/dev/null
    docker exec "$pg_container" psql -v ON_ERROR_STOP=1 -q -U postgres -d yhrm "$@" -f "/tmp/$name" >/dev/null \
        || die "psql $file failed"
}

echo '== 2/4 Dev tenant seed (owner = Keycloak user admin)'
run_psql "$dev_res/seed-dev-tenant.sql" -v "owner_identity=$owner_identity"

echo '== 3/4 Reference data (admin units, banks, code lists, number series)'
run_psql "$dev_res/seed-sample-reference.sql"

echo '   waiting for Keycloak...'
until curl -fsS -o /dev/null 'http://localhost:8180/realms/yourhrm/.well-known/openid-configuration'; do sleep 3; done
node "$root/infra/docker/keycloak/configure-sp8.mjs" >/dev/null || die 'Keycloak SP-8 configuration failed'

if [[ $sample_data -eq 1 ]]; then
    command -v node >/dev/null 2>&1 || die 'node not found on PATH (Node 22+ is needed for scripts/sample-data/seed.mjs).'
    start_hint='cd backend; SPRING_PROFILES_ACTIVE=dev ./gradlew :app:bootRun'
    deadline=$(( $(date +%s) + 900 ))
    if [[ $backend_was_up -eq 1 ]] && backend_up; then
        echo "== 4/4 Sample data - the backend was running before the reset: STOP it and start it again ($start_hint)"
        echo '   waiting for the backend to stop...'
        while backend_up; do
            (( $(date +%s) > deadline )) && die "Backend never restarted. Restart it ($start_hint), then run: node scripts/sample-data/seed.mjs"
            sleep 2
        done
    else
        echo "== 4/4 Sample data - start the backend now: $start_hint"
    fi
    echo "   waiting for $health_url ..."
    until backend_up; do
        (( $(date +%s) > deadline )) && die "Backend not healthy after 15 min. Start it ($start_hint), then run: node scripts/sample-data/seed.mjs"
        sleep 5
    done
    sleep 5   # let the dev release job / provisioning finish
    node "$root/scripts/sample-data/seed.mjs" \
        || die 'Sample data finished with failed steps (see ✗ above). The Core part can be re-run; for a clean People/T&A set run this script again.'
else
    if [[ $backend_was_up -eq 1 ]]; then
        echo '== Done. The backend was running during the reset: RESTART it (SPRING_PROFILES_ACTIVE=dev), then: node scripts/sample-data/seed.mjs'
    else
        echo '== Done. Start the backend (SPRING_PROFILES_ACTIVE=dev), then: node scripts/sample-data/seed.mjs'
    fi
fi
