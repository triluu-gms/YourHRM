<#
.SYNOPSIS
  Rebuilds the LOCAL development environment from scratch: fresh Docker volumes (all DDL reloaded, Keycloak realm
  re-imported), dev tenant seed, reference data and - optionally - the sample data set.

.DESCRIPTION
  DESTROYS the local Docker volumes yourhrm_pgdata and yourhrm_keycloak-data (and the dev object store with -Wipe).
  Local development only. Steps:
    1. docker compose down -v ; up -d  (infra/docker)       -> DDL 000..007 loaded, realm "yourhrm" imported
    2. dev/seed-dev-tenant.sql   (owner = Keycloak user "admin")
    3. dev/seed-sample-reference.sql (admin units, banks, code lists, number series)
    4. with -SampleData: waits for the backend (SPRING_PROFILES_ACTIVE=dev, started by you) and runs
       scripts/sample-data/seed.mjs

.EXAMPLE
  ./scripts/dev-reset.ps1                 # asks for confirmation, resets DB + Keycloak
  ./scripts/dev-reset.ps1 -Force -SampleData
#>
param(
    [switch]$Force,
    [switch]$SampleData
)
# Windows PowerShell 5.1 turns native stderr (docker progress output) into errors under 'Stop': check exit codes instead.
$ErrorActionPreference = 'Continue'
$root = Split-Path -Parent $PSScriptRoot
$compose = Join-Path $root 'infra/docker/docker-compose.yml'
$devRes = Join-Path $root 'backend/src/app/src/main/resources/dev'
$ownerIdentity = '018f0000-0000-7000-8000-0000000000ad'   # Keycloak user "admin" (infra/docker/keycloak/realm-yourhrm.json)

if (-not $Force) {
    $answer = Read-Host 'This DELETES all local YourHRM data (Docker volumes pgdata, keycloak-data). Type yes to continue'
    if ($answer -ne 'yes') { Write-Host 'Aborted.'; exit 1 }
}

$healthUrl = 'http://localhost:8080/actuator/health'
function Test-Backend {
    try { return (Invoke-WebRequest -UseBasicParsing -TimeoutSec 3 $healthUrl).StatusCode -eq 200 } catch { return $false }
}
# The backend registers the permission catalogue and provisions the dev tenant only at start-up: one that keeps running
# across the reset answers health checks but 403s every non-Core call. Remember it, so step 4 waits for a restart.
$backendWasUp = Test-Backend

Write-Host '== 1/4 Recreating Docker stack (DDL + Keycloak realm)'

# Preflight. On a fresh machine a stopped Docker Desktop (or a missing WSL2 backend) is the usual reason
# 'compose up' fails, and the raw docker error used to scroll away behind a generic throw.
if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    throw 'docker CLI not found on PATH. Install Docker Desktop, then open a new shell and re-run this script.'
}
docker info *> $null
if ($LASTEXITCODE -ne 0) {
    $info = (docker info 2>&1 | Out-String) -split "`r?`n"
    $hint = (($info | Where-Object { $_ -match 'ERROR|cannot find|daemon|npipe|permission denied' }) | Select-Object -First 4) -join "`n  "
    throw "Docker daemon not reachable. Start Docker Desktop, wait until it reports 'Running', then re-run this script.`n  $hint"
}

if (-not (Get-Command node -ErrorAction SilentlyContinue)) { throw 'node not found on PATH (Node 22+ configures the Keycloak realm).' }
Write-Host '   building the Keycloak extensions (e-mail one-time code, login theme)...'
& (Join-Path $root 'backend/gradlew.bat') -q -p (Join-Path $root 'infra/keycloak-extensions') jar
if ($LASTEXITCODE -ne 0) { throw 'Keycloak extension build failed' }

docker compose -f $compose down -v
$up = (docker compose -f $compose up -d 2>&1 | Out-String).Trim()
if ($LASTEXITCODE -ne 0) { throw "docker compose up failed:`n`n$up" }
if ($up) { Write-Host $up }

Write-Host '   waiting for the DDL load...'
$deadline = (Get-Date).AddMinutes(5)
do {
    Start-Sleep -Seconds 3
    $log = docker logs yhrm-postgres 2>&1 | Out-String
    if ($log -match 'ERROR:') { throw "DDL load failed:`n$log" }
} until ($log -match '\[yourhrm\] DDL loaded' -or (Get-Date) -gt $deadline)
if ($log -notmatch '\[yourhrm\] DDL loaded') { throw 'Timed out waiting for the DDL load' }
# initdb restarts the server once after the scripts: wait until it accepts connections again
do { Start-Sleep -Seconds 2; docker exec yhrm-postgres pg_isready -U postgres -d yhrm *> $null } until ($LASTEXITCODE -eq 0)

function Invoke-Psql([string]$file, [string[]]$extra = @()) {
    docker cp $file "yhrm-postgres:/tmp/$(Split-Path -Leaf $file)" | Out-Null
    docker exec yhrm-postgres psql -v ON_ERROR_STOP=1 -q -U postgres -d yhrm @extra -f "/tmp/$(Split-Path -Leaf $file)" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "psql $file failed" }
}

Write-Host '== 2/4 Dev tenant seed (owner = Keycloak user admin)'
Invoke-Psql (Join-Path $devRes 'seed-dev-tenant.sql') @('-v', "owner_identity=$ownerIdentity")

Write-Host '== 3/4 Reference data (admin units, banks, code lists, number series)'
Invoke-Psql (Join-Path $devRes 'seed-sample-reference.sql')

Write-Host '   waiting for Keycloak...'
do {
    Start-Sleep -Seconds 3
    try { $ok = (Invoke-WebRequest -UseBasicParsing 'http://localhost:8180/realms/yourhrm/.well-known/openid-configuration').StatusCode -eq 200 } catch { $ok = $false }
} until ($ok)
node (Join-Path $root 'infra/docker/keycloak/configure-sp8.mjs') | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Keycloak SP-8 configuration failed' }

if ($SampleData) {
    if (-not (Get-Command node -ErrorAction SilentlyContinue)) {
        throw 'node not found on PATH (Node 22+ is needed for scripts/sample-data/seed.mjs).'
    }
    $startHint = "cd backend; `$env:SPRING_PROFILES_ACTIVE='dev'; ./gradlew.bat :app:bootRun"
    $deadline = (Get-Date).AddMinutes(15)
    if ($backendWasUp -and (Test-Backend)) {
        Write-Host "== 4/4 Sample data - the backend was running before the reset: STOP it and start it again ($startHint)"
        Write-Host '   waiting for the backend to stop...'
        while (Test-Backend) {
            if ((Get-Date) -gt $deadline) { throw "Backend never restarted. Restart it ($startHint), then run: node scripts/sample-data/seed.mjs" }
            Start-Sleep -Seconds 2
        }
    } else {
        Write-Host "== 4/4 Sample data - start the backend now: $startHint"
    }
    Write-Host "   waiting for $healthUrl ..."
    while (-not (Test-Backend)) {
        if ((Get-Date) -gt $deadline) { throw "Backend not healthy after 15 min. Start it ($startHint), then run: node scripts/sample-data/seed.mjs" }
        Start-Sleep -Seconds 5
    }
    Start-Sleep -Seconds 5   # let the dev release job / provisioning finish
    node (Join-Path $root 'scripts/sample-data/seed.mjs')
    if ($LASTEXITCODE -ne 0) {
        throw 'Sample data finished with failed steps (see the failed steps above). The Core part can be re-run; for a clean People/T&A set run this script again.'
    }
} elseif ($backendWasUp) {
    Write-Host '== Done. The backend was running during the reset: RESTART it (SPRING_PROFILES_ACTIVE=dev), then: node scripts/sample-data/seed.mjs'
} else {
    Write-Host '== Done. Start the backend (SPRING_PROFILES_ACTIVE=dev), then: node scripts/sample-data/seed.mjs'
}
