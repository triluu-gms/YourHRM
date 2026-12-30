-- saas: background report exports and scheduled reports (BR-SAAS-053 / 048), worker access.
--   The export worker and the schedule runner work across tenants on the platform pool (claim with SKIP LOCKED, then
--   run each export in the requester's TenantContext): yhrm_platform needs SELECT / UPDATE on the two tables that
--   V202612310100 created with a platform policy but granted only to yhrm_app_saas. No DELETE: rows are kept as the
--   audit of who exported what; an expired export only loses its file.
--   attempts: a RUNNING export whose worker stopped is claimed again (at most 3 attempts).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

GRANT SELECT, UPDATE ON saas.report_export TO yhrm_platform;
GRANT SELECT, INSERT, UPDATE ON saas.report_schedule TO yhrm_platform;
GRANT INSERT ON saas.report_export TO yhrm_platform;

ALTER TABLE saas.report_export ADD COLUMN attempts int NOT NULL DEFAULT 0;
COMMENT ON COLUMN saas.report_export.attempts IS 'pii:P0 worker attempts (a stale RUNNING export is retried)';
CREATE INDEX report_export_queue_ix ON saas.report_export (requested_at) WHERE status IN ('QUEUED','RUNNING');
CREATE INDEX report_schedule_owner_ix ON saas.report_schedule (tenant_id, owner_user);
