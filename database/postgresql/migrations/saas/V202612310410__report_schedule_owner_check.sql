-- saas: scheduled reports run only while their owner may run them (BR-SAAS-048, D-dev2-14).
--   Each run uses the owner's CURRENT permissions, scope and masking. When the owner's account is no longer ACTIVE
--   (deactivated, locked, former employee) or the owner may no longer export the report, the runner pauses the
--   schedule: active = false, last_status = 'PAUSED_OWNER_INELIGIBLE', paused_reason says why; the owner is notified
--   in-app and the pause is in the tenant audit. A paused schedule is never resumed automatically.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE saas.report_schedule
  ADD COLUMN paused_at     timestamptz,
  ADD COLUMN paused_reason text;
COMMENT ON COLUMN saas.report_schedule.paused_at IS 'pii:P0 when the runner paused the schedule (owner not eligible)';
COMMENT ON COLUMN saas.report_schedule.paused_reason IS
  'pii:P0 why: user-<status> (account not ACTIVE) or the refusal code of the report (export-not-permitted, not-found)';
COMMENT ON COLUMN saas.report_schedule.last_status IS
  'pii:P0 QUEUED | READY | FAILED of the last run, or PAUSED_OWNER_INELIGIBLE';
