-- SP-8 decision (2026-12-09, option c): a DEDICATED tenant signs in through its own Keycloak realm, so its password,
-- lockout and session policy are its own; SHARED tenants stay in the shared realm under the platform floor policy.
SET lock_timeout = '3s';

ALTER TABLE saas.tenant ADD COLUMN identity_realm text;
ALTER TABLE saas.tenant ADD CONSTRAINT tenant_identity_realm_ck
  CHECK (identity_realm IS NULL OR (tier = 'DEDICATED' AND identity_realm ~ '^yhrm-t-[a-z0-9-]{1,50}$'));
ALTER TABLE saas.tenant ADD CONSTRAINT tenant_identity_realm_uq UNIQUE (identity_realm);
COMMENT ON COLUMN saas.tenant.identity_realm IS
  'pii:P0 Keycloak realm of a DEDICATED tenant (yhrm-t-<slug>); NULL = the shared realm (ADR-0005, SP-8)';
