# Local development environment

Phase 1 stack for one developer laptop (tested target: Windows 11, 8 GB RAM, Docker Desktop on WSL2).

| Service | URL / port | Login (local only) | Purpose |
|---|---|---|---|
| PostgreSQL 17 | `localhost:5432`, database `yhrm` | `postgres` / `postgres_dev`; module roles `yhrm_app_core` … / `yhrm_dev` | All schemas, loaded from `database/postgresql/ddl/` on first start |
| Keycloak 26 | http://localhost:8180 | `admin` / `admin_dev` | Authentication (ADR-0005): realms `yourhrm` and `yourhrm-ops`, see below |
| Valkey 8 | `localhost:6379` | — | Cache (ADR-0002) |
| Mailpit | UI http://localhost:8025, SMTP `localhost:1025` | — | Catches all e-mail: OTP, notifications, payslip PDFs |
| OpenBao (profile `full`) | http://localhost:8200 | token `root_dev` | Secrets / transit encryption (ADR-0017, ADR-0026) |

Not in the local stack: Kafka (Phase 2, ADR-0004 rev. 2), PgBouncer and object storage (added when the walking skeleton needs them, US-TECH backlog).

## Prerequisites (one time)
1. **JDK 25** (Temurin), **Node.js 22**, **Git**.
2. **WSL2 + Docker Desktop**, then **restart Windows**.
3. Start Docker Desktop once and accept the licence. Settings → Resources should show the WSL2 backend.
4. Optional: `C:\Users\<you>\.wslconfig` caps WSL memory (3 GB on an 8 GB laptop).

## Daily use (from the repo root)
```powershell
docker compose -f infra/docker/docker-compose.yml up -d            # core stack
docker compose -f infra/docker/docker-compose.yml --profile full up -d   # + OpenBao
docker compose -f infra/docker/docker-compose.yml ps
docker compose -f infra/docker/docker-compose.yml logs -f postgres
docker compose -f infra/docker/docker-compose.yml down             # stop (data kept)
docker compose -f infra/docker/docker-compose.yml down -v          # stop and DELETE all local data
```

## Database
- On the **first** start of an empty volume, `postgres/initdb/10-yhrm-ddl.sh` loads the frozen baseline `000_…` → `007_…` from `database/postgresql/ddl/` into `yhrm` and sets a local password on every `yhrm_*` login role.
- Then apply the migrations (Flyway, `database/postgresql/migrations/README.md`). The first run on a volume loaded by initdb needs the baseline flag; later runs (after every pull) do not:
  `cd backend && ./gradlew :app:dbMigrate -PbaselineExisting` (once), then `./gradlew :app:dbMigrate`. Set `YHRM_DB_URL` when `POSTGRES_PORT` is not 5432.
- Connect as a module role to see RLS working: `psql -h localhost -U yhrm_app_hr -d yhrm`, then `SELECT set_config('app.tenant_id', '<uuid>', false);`. With no tenant set, every tenant table returns 0 rows.
- The DDL files are each Flyway location's `V1__baseline.sql` (DESIGN.md §12) and must not be edited; changes are migrations.

## Keycloak realms
`--import-realm` loads two realms from `keycloak/` on start, each only when it does not exist yet (an existing
`keycloak-data` volume keeps its realms and only gains the missing one; `down -v` re-imports both):

| Realm | Client | Users (local only) | Used by |
|---|---|---|---|
| `yourhrm` (tenants) | `yourhrm-web` (public, direct access grant) | `admin` / `admin_dev`, `employee` / `employee_dev` | Tenant admin web and ESS: `/bff/login`, every `/api/**` except the back-office |
| `yourhrm-ops` (operators, BR-SAAS-033) | `yourhrm-ops-web` (public, direct access grant) | one `op.*` user per role group, password `Operator_dev1` | Operator console `/platform/**`: `/bff/platform/login`, `/api/v1/platform/**` |

Login flow (SP-8, `docs/02-architecture/spikes/SP-8-keycloak.md`): `node infra/docker/keycloak/configure-sp8.mjs`
(run by `scripts/dev-reset.*`, idempotent, also upgrades an existing volume) binds the browser flow `yhrm browser`:
username first; former employees (`yhrm_login_mode=EMAIL_OTP`) get only an e-mail one-time code (extension
`yhrm-email-otp`, `infra/keycloak-extensions`, mounted into `/opt/keycloak/providers`: build it with
`backend/gradlew -p infra/keycloak-extensions jar` before `up`); everyone else password, plus TOTP or e-mail code when
`yhrm_mfa_required=true` or on step-up (`acr_values=step-up` → `acr` step-up, level 2). Codes arrive in Mailpit.
`python3 infra/docker/keycloak/verify-sp8.py` checks the four paths end to end. The dev BFF's form login uses the direct
grant and bypasses this flow (no MFA): the redirect login (`/bff/login?acr_values=…`) goes through it.

Dedicated tenants (SP-8 decision c): provisioning a tenant with `"tier":"DEDICATED"` creates its own realm
`yhrm-t-<slug>`, a copy of `yourhrm` (flows, theme, clients; no users, keys or service accounts; `tenant_id` claim fixed
to the tenant). The copy is made by the `master`-realm client `yhrm-realm-admin` (secret `yhrm_realm_admin_dev`, role
`create-realm`), which `configure-sp8.mjs` creates; the partial export of `yourhrm` needs `view-clients` on
`yhrm-backend-admin`. Sign in to such a tenant at `/login?realm=yhrm-t-<slug>` (dev BFF). The backend accepts tokens of
`http://localhost:8180/realms/yhrm-t-*` (`yhrm.auth.jwt.dedicated-issuer-prefix`) only for the tenant of that realm.
After changing `yourhrm` (e.g. re-running `configure-sp8.mjs`), the nightly realm sync copies the change to every
dedicated realm; to do it at once, use the console's Maintenance page or `POST /api/v1/platform/ops/identity-realms/sync`.

Operator realm roles are the backend's `PlatformOperator` roles (frontend `modules/platform/menu.ts`, `PlatformRoles`);
each group carries its realm roles and each dev user belongs to one group:

| User | Group | Realm roles |
|---|---|---|
| `op.legal` | `legal-authors` | LEGAL_AUTHOR |
| `op.legal-approver` | `legal-approvers` | LEGAL_APPROVER, LEGAL_PUBLISHER |
| `op.commercial` | `commercial` | COMMERCIAL_ADMIN |
| `op.sre` | `platform-ops` | PLATFORM_OPS |
| `op.support` | `support` | SUPPORT_AGENT |
| `op.masterdata` | `master-data-authors` | MASTER_DATA_AUTHOR |
| `op.masterdata-approver` | `master-data-approvers` | MASTER_DATA_APPROVER |
| `op.security` | `security` | SECURITY_OFFICER |

Authors and approvers are separate users because the backend enforces four-eyes (a pack or master-data release is
never approved by its author). To give one person several roles, add them to more groups in the Keycloak admin
console (realm `yourhrm-ops` → Users → Groups). Operator tokens carry no `tenant_id` claim; the backend refuses
any operator token that does.

The backend accepts operator tokens only from `yhrm.platform.jwt.issuer-uri`; the `dev` profile sets it to
`http://localhost:8180/realms/yourhrm-ops` (override with `YHRM_PLATFORM_JWT_ISSUER_URI`). Unset, `/api/v1/platform/**`
is closed. The issuer is taken from the URL the token was requested at, so the dev BFF and the backend must both use
`localhost:8180` (or both the same other host name). Local only: no MFA and no IP allow-list, which US-SAAS-013
requires in every other environment.

## Overrides
Copy `.env.example` to `.env` in this folder to change ports or passwords.
