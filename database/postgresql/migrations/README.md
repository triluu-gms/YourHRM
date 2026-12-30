# Schema migrations (Flyway, ADR-0031)

Since 2026-12-07 the files in [`../ddl/`](../ddl/) `000`–`007` are a **frozen baseline**. Every
change to the database after that date is a migration in this folder.

## Layout

| Flyway location | Baseline (`V1__baseline`) | New migrations | History table | Runs as |
|---|---|---|---|---|
| `bootstrap` | `ddl/000_extensions_roles.sql` | `migrations/bootstrap/` | `public.flyway_history_bootstrap` | admin (superuser): roles, extensions, `sys` |
| `saas` | `ddl/001_saas.sql` | `migrations/saas/` | `saas.flyway_schema_history` | `yhrm_migrator`, `SET ROLE yhrm_owner` |
| `core` | `ddl/002_core.sql` (+ `audit`) | `migrations/core/` | `core.flyway_schema_history` | same |
| `hr` | `ddl/003_hr.sql` | `migrations/hr/` | `hr.flyway_schema_history` | same |
| `att` | `ddl/004_att.sql` | `migrations/att/` | `att.flyway_schema_history` | same |
| `pay` | `ddl/005_pay.sql` | `migrations/pay/` | `pay.flyway_schema_history` | same |
| `rec` | `ddl/006_rec.sql` | `migrations/rec/` | `rec.flyway_schema_history` | same |
| `publications` | `ddl/007_publications.sql` | `migrations/publications/` | `public.flyway_history_publications` | admin |

The locations run in the order of the table. The build packages them into the backend jar under
`db/migration/<location>/`. Each `ddl/` file becomes `V1__baseline.sql`, with its psql
meta-commands (`\set ON_ERROR_STOP on`) commented out (`backend/src/app/build.gradle.kts`,
task `generateDbMigrations`). The runner is `vn.yourhrm.migration.SchemaMigrator`.

## Writing a migration

- **File name:** `<location>/V<yyyyMMddHHmm>__<what_changes>.sql`, using the time you create it, in UTC or VN time,
  but always later than every migration already merged. Never edit a merged migration: Flyway
  validates checksums and refuses to start on a database where an applied file changed.
- **Expand/contract** (DESIGN §12):
  - Add nullable columns and new tables first. Switch reads in the next release; drop in the one after.
  - Never rename a column and never `ALTER COLUMN TYPE` on a large table.
  - Add constraints `NOT VALID`, then `VALIDATE`.
  - Make `NOT NULL` a validated `CHECK`.
  - Start every file with `SET lock_timeout = '3s';` and a `SET statement_timeout = '…';` (squawk rule
    `require-statement-timeout`).
- **Concurrent index builds:** `CREATE INDEX CONCURRENTLY` cannot run inside a transaction, so it
  needs its own file with the matching `.sql.conf` (`executeInTransaction=false`).
- **Classify new columns:** every new column gets `COMMENT ON COLUMN … IS 'pii:Px …'` in the same file.
- **Published tables:** a change to a table in a `pub_rpt_*` publication also needs a
  `publications/` migration and the reporting landing change (DESIGN §11).
- **Ownership:** module locations run with the role `yhrm_owner`, so new objects are owned by it.
  `bootstrap/` and `publications/` run as admin, so a file there that creates objects must
  `SET ROLE yhrm_owner;` and `RESET ROLE;` itself.
- **Data:** tenant seed data is not a migration (ADR-0031 §6).

## Running

```bash
# local stack (infra/docker): apply every pending migration
cd backend && ./gradlew :app:dbMigrate
# first run on a database that was loaded from ddl/ by psql (docker initdb volume): add -PbaselineExisting
cd backend && ./gradlew :app:dbMigrate -PbaselineExisting
```

Connection: `YHRM_DB_URL`, admin `YHRM_DB_ADMIN_USER`/`YHRM_DB_ADMIN_PASSWORD`, migrator
`YHRM_DB_MIGRATOR_USER`/`YHRM_DB_MIGRATOR_PASSWORD`. The defaults are the infra/docker
development values.

`-PbaselineExisting` marks a location whose objects already exist but which has no history table
as `1` (baseline), then applies the newer migrations. Use it only on a database that was loaded
from the **frozen** baseline. A database loaded from an older `ddl/` must first be compared with a
fresh one (catalog diff) or recreated.

## Checks (US-TECH-027/028)

- **CI** (`.github/workflows/ci.yml`): squawk (rules in `/.squawk.toml`) and the naming/ordering rules run on every
  migration file a change adds (`scripts/ci/lint-new-migrations.sh <base>`); a changed merged migration fails. The
  upgrade test loads `ddl/000–007` by psql (infra/docker initdb), runs `./gradlew :app:dbMigrate -PbaselineExisting`,
  a second (no-op) run and `./gradlew :app:dbCheck`.
- **Start-up:** the application compares the migrations it ships with `sys.schema_migrations_applied()`
  (`bootstrap/V202612221000`) and refuses to start on a database that is behind (`yhrm.schema-check.mode`: `fail`
  default, `warn` in the dev profile, `off`). `./gradlew :app:dbCheck` runs the same check from the command line
  (exit 1 = behind), e.g. as a pre-rollout step.

Integration tests (`PostgresTestDatabase`) build their database with the same runner, so every
build applies the baseline and all migrations from scratch. `SchemaMigrationIT` also upgrades a
psql-loaded baseline and compares its catalog with the Flyway-built one.
