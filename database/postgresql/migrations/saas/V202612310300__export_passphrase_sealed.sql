-- saas: the offboarding archive passphrase is stored sealed, never in clear (D-dev2-03, PM 2026-12-15).
--   tenant_export.passphrase (text) -> passphrase_enc (bytea): an envelope of the tenant's data key (key service,
--   software root OD-10, wrapped by the tenant KEK; AES-256-GCM, associated data = purpose EXPORT + export id). The
--   application seals it when the export is built and opens it only for the owner (MFA step-up acr >= 2) or an
--   operator with a reason (operator access log + platform audit). It is set to NULL when the link expires and at
--   the purge; destroying the tenant KEK crypto-shreds whatever is left.
--   A clear passphrase cannot be sealed in SQL: READY exports that still have one get expires_at = now(), so the
--   next expiry run deletes their file and marks them EXPIRED (the owner requests a new export), then the clear
--   column is dropped.
--   Operator hand-over of the link / passphrase is logged in the tenant-visible operator access log with the new
--   access type OFFBOARDING_HANDOVER (no support grant: the tenant may no longer be able to sign in).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE saas.tenant_export ADD COLUMN passphrase_enc bytea;
COMMENT ON COLUMN saas.tenant_export.passphrase_enc IS
  'pii:P3 sealed archive passphrase (envelope: tenant data key + AES-256-GCM, purpose EXPORT); NULL after expiry or purge';

UPDATE saas.tenant_export SET expires_at = now(), version = version + 1
 WHERE passphrase IS NOT NULL AND status = 'READY';
ALTER TABLE saas.tenant_export DROP COLUMN passphrase;

ALTER TABLE saas.operator_access_log DROP CONSTRAINT operator_access_log_type_ck;
ALTER TABLE saas.operator_access_log ADD CONSTRAINT operator_access_log_type_ck
  CHECK (access_type IN ('SUPPORT_SESSION','IMPERSONATION','BREAK_GLASS','OFFBOARDING_HANDOVER'));
ALTER TABLE saas.operator_access_log DROP CONSTRAINT operator_access_log_grant_ck;
ALTER TABLE saas.operator_access_log ADD CONSTRAINT operator_access_log_grant_ck
  CHECK ((access_type IN ('BREAK_GLASS','OFFBOARDING_HANDOVER')) = (support_grant_id IS NULL));
