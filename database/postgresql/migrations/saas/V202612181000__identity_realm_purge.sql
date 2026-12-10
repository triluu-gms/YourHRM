-- Tenant purge, identity step (P8, SP-8 decision c): the own Keycloak realm of a DEDICATED tenant is deleted once the
-- tenant is TERMINATED. identity_realm keeps the name for the purge certificate; identity_purged_at says when.
SET lock_timeout = '3s';

ALTER TABLE saas.tenant ADD COLUMN identity_purged_at timestamptz;
ALTER TABLE saas.tenant ADD CONSTRAINT tenant_identity_purged_ck
  CHECK (identity_purged_at IS NULL OR (identity_realm IS NOT NULL AND state IN ('TERMINATED', 'PURGED')));
COMMENT ON COLUMN saas.tenant.identity_purged_at IS
  'pii:P0 When the purge deleted the DEDICATED tenant''s own identity realm (identity_realm); NULL = not deleted';
