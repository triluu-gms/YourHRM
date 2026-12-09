-- Tenant purge, identity step, for SHARED tenants too: their Keycloak Organization and its members' accounts are
-- deleted from the shared realm, so identity_purged_at no longer requires an own realm.
SET lock_timeout = '3s';

ALTER TABLE saas.tenant DROP CONSTRAINT tenant_identity_purged_ck;
ALTER TABLE saas.tenant ADD CONSTRAINT tenant_identity_purged_ck
  CHECK (identity_purged_at IS NULL OR state IN ('TERMINATED', 'PURGED'));
COMMENT ON COLUMN saas.tenant.identity_purged_at IS
  'pii:P0 When the purge deleted the tenant''s identities: its own realm (DEDICATED, identity_realm) or its Organization and members in the shared realm (SHARED); NULL = not yet';
