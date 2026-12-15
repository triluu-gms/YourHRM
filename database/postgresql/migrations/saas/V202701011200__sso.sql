-- saas: tenant SSO (BR-SAAS-040 Google Workspace / Microsoft Entra ID over OIDC; BR-SAAS-041 any SAML 2.0 / OIDC IdP
-- per tenant, claim mapping, JIT link to existing users, "SSO only" per user group). Phase 2.
--
--   * identity_provider_config [T] : one SSO connection of the tenant. Keycloak holds the broker and the client secret
--                                    (ADR-0005: no credential in saas; client_secret_set only says one was given).
--                                    Alias unique per tenant; the Keycloak alias (broker_alias) is unique platform
--                                    wide because shared-realm brokers live side by side. match_claim says how a
--                                    federated user is matched (EMAIL | UPN | EMPLOYEE_CODE); jit_link links the first
--                                    SSO sign-in to the EXISTING user with that value (never creates one).
--   * sso_policy [T]               : the role codes ("user groups", D-dev3-01) whose holders sign in through SSO only
--                                    (Keycloak user attribute yhrm_sso_only, enforced by the browser flow); the owner
--                                    keeps password sign-in as the tenant's own break-glass unless switched off.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE saas.identity_provider_config (
  tenant_id           uuid        NOT NULL,
  id                  uuid        NOT NULL DEFAULT sys.uuid_v7(),
  alias               text        NOT NULL,
  broker_alias        text        NOT NULL,
  preset              text        NOT NULL,
  protocol            text        NOT NULL,
  display_name        text        NOT NULL,
  client_id           text,
  client_secret_set   boolean     NOT NULL DEFAULT false,
  entra_tenant        text,
  issuer              text,
  authorization_url   text,
  token_url           text,
  jwks_url            text,
  saml_entity_id      text,
  saml_sso_url        text,
  saml_signing_cert   text,
  match_claim         text        NOT NULL DEFAULT 'EMAIL',
  claim_name          text,
  email_domains       text[]      NOT NULL DEFAULT '{}',
  jit_link            boolean     NOT NULL DEFAULT true,
  enabled             boolean     NOT NULL DEFAULT false,
  sync_status         text        NOT NULL DEFAULT 'PENDING',
  sync_error          text,
  synced_at           timestamptz,
  version             int         NOT NULL DEFAULT 1,
  created_by          uuid,
  created_at          timestamptz NOT NULL DEFAULT now(),
  updated_by          uuid,
  updated_at          timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT identity_provider_config_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT identity_provider_config_alias_uq UNIQUE (tenant_id, alias),
  CONSTRAINT identity_provider_config_alias_ck CHECK (alias ~ '^[a-z0-9][a-z0-9-]{1,38}[a-z0-9]$'),
  CONSTRAINT identity_provider_config_preset_ck CHECK (preset IN ('GOOGLE','ENTRA','OIDC','SAML')),
  CONSTRAINT identity_provider_config_protocol_ck
    CHECK ((protocol = 'SAML') = (preset = 'SAML') AND protocol IN ('OIDC','SAML')),
  CONSTRAINT identity_provider_config_match_ck CHECK (match_claim IN ('EMAIL','UPN','EMPLOYEE_CODE')),
  CONSTRAINT identity_provider_config_claim_ck CHECK (match_claim = 'EMAIL' OR claim_name IS NOT NULL),
  CONSTRAINT identity_provider_config_sync_ck CHECK (sync_status IN ('PENDING','SYNCED','FAILED','REMOVED'))
);
CREATE UNIQUE INDEX identity_provider_config_broker_uq ON saas.identity_provider_config (broker_alias);
COMMENT ON TABLE saas.identity_provider_config IS
  '[T] Tenant SSO connection (BR-SAAS-040/041); the Keycloak broker and its secret live in Keycloak.';
COMMENT ON COLUMN saas.identity_provider_config.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.identity_provider_config.id IS 'pii:P0';
COMMENT ON COLUMN saas.identity_provider_config.alias IS 'pii:P0 tenant-chosen alias';
COMMENT ON COLUMN saas.identity_provider_config.broker_alias IS 'pii:P0 Keycloak identity-provider alias';
COMMENT ON COLUMN saas.identity_provider_config.preset IS 'pii:P0 GOOGLE | ENTRA | OIDC | SAML';
COMMENT ON COLUMN saas.identity_provider_config.protocol IS 'pii:P0';
COMMENT ON COLUMN saas.identity_provider_config.display_name IS 'pii:P0 label on the sign-in page';
COMMENT ON COLUMN saas.identity_provider_config.client_id IS 'pii:P0 OIDC client id (public)';
COMMENT ON COLUMN saas.identity_provider_config.client_secret_set IS 'pii:P0 a secret was given to Keycloak; never stored here';
COMMENT ON COLUMN saas.identity_provider_config.entra_tenant IS 'pii:P0 Entra directory id';
COMMENT ON COLUMN saas.identity_provider_config.issuer IS 'pii:P0';
COMMENT ON COLUMN saas.identity_provider_config.authorization_url IS 'pii:P0';
COMMENT ON COLUMN saas.identity_provider_config.token_url IS 'pii:P0';
COMMENT ON COLUMN saas.identity_provider_config.jwks_url IS 'pii:P0';
COMMENT ON COLUMN saas.identity_provider_config.saml_entity_id IS 'pii:P0';
COMMENT ON COLUMN saas.identity_provider_config.saml_sso_url IS 'pii:P0';
COMMENT ON COLUMN saas.identity_provider_config.saml_signing_cert IS 'pii:P0 public signing certificate of the IdP';
COMMENT ON COLUMN saas.identity_provider_config.match_claim IS 'pii:P0 EMAIL | UPN | EMPLOYEE_CODE';
COMMENT ON COLUMN saas.identity_provider_config.claim_name IS 'pii:P0 source claim / SAML attribute';
COMMENT ON COLUMN saas.identity_provider_config.email_domains IS 'pii:P0 home-IdP discovery domains';
COMMENT ON COLUMN saas.identity_provider_config.jit_link IS 'pii:P0 link the first SSO sign-in to the existing user';
COMMENT ON COLUMN saas.identity_provider_config.enabled IS 'pii:P0';
COMMENT ON COLUMN saas.identity_provider_config.sync_status IS 'pii:P0 PENDING | SYNCED | FAILED | REMOVED';
COMMENT ON COLUMN saas.identity_provider_config.sync_error IS 'pii:P0 short error, never a secret';
COMMENT ON COLUMN saas.identity_provider_config.synced_at IS 'pii:P0';
COMMENT ON COLUMN saas.identity_provider_config.version IS 'pii:P0 optimistic lock';
COMMENT ON COLUMN saas.identity_provider_config.created_by IS 'pii:P1 core.user_account (soft)';
COMMENT ON COLUMN saas.identity_provider_config.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.identity_provider_config.updated_by IS 'pii:P1 core.user_account (soft)';
COMMENT ON COLUMN saas.identity_provider_config.updated_at IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.identity_provider_config'::regclass);
GRANT SELECT, INSERT, UPDATE, DELETE ON saas.identity_provider_config TO yhrm_app_saas;

CREATE TABLE saas.sso_policy (
  tenant_id            uuid        NOT NULL,
  sso_only_role_codes  text[]      NOT NULL DEFAULT '{}',
  owner_password_kept  boolean     NOT NULL DEFAULT true,
  version              int         NOT NULL DEFAULT 1,
  updated_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT sso_policy_pk PRIMARY KEY (tenant_id)
);
COMMENT ON TABLE saas.sso_policy IS '[T] "SSO only" user groups of the tenant (BR-SAAS-041).';
COMMENT ON COLUMN saas.sso_policy.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.sso_policy.sso_only_role_codes IS 'pii:P0 Core role codes whose holders sign in through SSO only';
COMMENT ON COLUMN saas.sso_policy.owner_password_kept IS 'pii:P0 the tenant owner keeps password sign-in (break-glass)';
COMMENT ON COLUMN saas.sso_policy.version IS 'pii:P0';
COMMENT ON COLUMN saas.sso_policy.updated_by IS 'pii:P1 core.user_account (soft)';
COMMENT ON COLUMN saas.sso_policy.updated_at IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.sso_policy'::regclass);
GRANT SELECT, INSERT, UPDATE ON saas.sso_policy TO yhrm_app_saas;

ALTER TABLE saas.identity_action DROP CONSTRAINT identity_action_action_ck;
ALTER TABLE saas.identity_action ADD CONSTRAINT identity_action_action_ck CHECK (action IN ('POLICY_PUSHED',
    'FORCE_LOGOUT_USER','FORCE_LOGOUT_TENANT','LOGOUT_EVERYWHERE','LOGOUT_SESSION','MFA_RESET','MFA_REQUIREMENT_SET',
    'LOGIN_DISABLED','LOGIN_ENABLED','LOGIN_SWITCHED_TO_EMAIL_OTP','LOGIN_RESTORED_PASSWORD','LEAVER_NO_EMAIL',
    'SSO_CONNECTION_PUSHED','SSO_CONNECTION_REMOVED','SSO_ONLY_SET'));
