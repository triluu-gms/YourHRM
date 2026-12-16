-- saas: sandbox end reminders and entitlements (BR-SAAS-031, D-dev2-20 / D-dev2-21).
--   The requester is reminded 7 days and 1 day before the sandbox ends (once each); the columns record when.
--   The sandbox has no subscription (never billed); its capabilities are the source's at creation, written as
--   OVERRIDE entitlements of the sandbox tenant that end with the sandbox (saas.entitlement, no new table).
--   The sandbox lifetime is the plan's limit sandbox.days when the source's plan has one, else yhrm.saas.sandbox.days
--   (30) [PO-confirm D-dev2-21]; not extendable: a new sandbox is requested instead.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE saas.tenant_sandbox
  ADD COLUMN reminded_7d_at timestamptz,
  ADD COLUMN reminded_1d_at timestamptz;
COMMENT ON COLUMN saas.tenant_sandbox.reminded_7d_at IS 'pii:P0 when the 7-day end reminder was sent';
COMMENT ON COLUMN saas.tenant_sandbox.reminded_1d_at IS 'pii:P0 when the 1-day end reminder was sent';
