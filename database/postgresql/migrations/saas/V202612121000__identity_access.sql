-- saas: identity and access as users see it (EP-SAAS-04; BR-SAAS-038, 039, 043, 045; US-SAAS-021..029).
-- Keycloak owns every credential, OTP, MFA enrolment and session (ADR-0005, SKILL rule 2): these tables hold only
-- the tenant's POLICY (pushed to Keycloak through the IdentityProvider SPI), an append-only log of the admin
-- actions taken against Keycloak (force logout, MFA reset, login-mode switch) and the ESS activation tracking
-- (who was sent an activation e-mail, who was skipped for lack of e-mail, R3-05). No password, code, token or
-- e-mail address is stored here.
-- Row audit (audit.attach_row_audit) is attached in migrations/core/V202612121000__identity_row_audit.sql, because
-- audit.* does not exist yet when the saas location runs.
SET lock_timeout = '3s';

-- -----------------------------------------------------------------------------
-- Tenant identity policy (one row per tenant; absent = product defaults)
-- -----------------------------------------------------------------------------
CREATE TABLE saas.identity_policy (
  tenant_id                 uuid NOT NULL,
  id                        uuid NOT NULL DEFAULT sys.uuid_v7(),
  -- password policy (BR-SAAS-038, US-SAAS-022)
  password_min_length       int  NOT NULL DEFAULT 10,
  password_min_upper        int  NOT NULL DEFAULT 1,
  password_min_lower        int  NOT NULL DEFAULT 1,
  password_min_digits       int  NOT NULL DEFAULT 1,
  password_min_special      int  NOT NULL DEFAULT 0,
  password_history          int  NOT NULL DEFAULT 5,
  password_max_age_days     int,                                   -- NULL = passwords never expire
  password_breached_check   boolean NOT NULL DEFAULT true,         -- offline breached-password list (Keycloak blacklist)
  lockout_max_failures      int  NOT NULL DEFAULT 5,
  lockout_minutes           int  NOT NULL DEFAULT 15,
  -- MFA (BR-SAAS-039, US-SAAS-023/024). Privileged roles come from Core (TenantUserDirectory SPI); these add to them.
  mfa_extra_role_codes      text[] NOT NULL DEFAULT '{}',
  mfa_ess_required          boolean NOT NULL DEFAULT false,
  mfa_email_otp_allowed     boolean NOT NULL DEFAULT true,
  -- sessions (BR-SAAS-043, US-SAAS-025; web only, mobile P2)
  session_idle_minutes      int  NOT NULL DEFAULT 30,
  session_max_hours         int  NOT NULL DEFAULT 10,
  session_max_concurrent    int,                                   -- NULL = no cap
  -- ESS activation (BR-SAAS-045, US-SAAS-028)
  activation_link_hours     int  NOT NULL DEFAULT 72,
  activation_max_resends    int  NOT NULL DEFAULT 3,
  -- push to the identity provider
  sync_status               text NOT NULL DEFAULT 'PENDING',
  synced_at                 timestamptz,
  sync_error                text,
  created_at                timestamptz NOT NULL DEFAULT now(),
  created_by                uuid,
  updated_at                timestamptz NOT NULL DEFAULT now(),
  updated_by                uuid,
  version                   int NOT NULL DEFAULT 0,
  CONSTRAINT identity_policy_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT identity_policy_tenant_uq UNIQUE (tenant_id),
  CONSTRAINT identity_policy_length_ck CHECK (password_min_length BETWEEN 8 AND 128),
  CONSTRAINT identity_policy_complexity_ck CHECK (password_min_upper >= 0 AND password_min_lower >= 0
      AND password_min_digits >= 0 AND password_min_special >= 0
      AND password_min_upper + password_min_lower + password_min_digits + password_min_special <= password_min_length),
  CONSTRAINT identity_policy_history_ck CHECK (password_history BETWEEN 0 AND 24),
  CONSTRAINT identity_policy_max_age_ck CHECK (password_max_age_days IS NULL OR password_max_age_days BETWEEN 1 AND 3650),
  CONSTRAINT identity_policy_lockout_ck CHECK (lockout_max_failures BETWEEN 3 AND 20 AND lockout_minutes BETWEEN 1 AND 1440),
  CONSTRAINT identity_policy_session_ck CHECK (session_idle_minutes BETWEEN 5 AND 720
      AND session_max_hours BETWEEN 1 AND 720 AND session_idle_minutes <= session_max_hours * 60
      AND (session_max_concurrent IS NULL OR session_max_concurrent BETWEEN 1 AND 50)),
  CONSTRAINT identity_policy_activation_ck CHECK (activation_link_hours BETWEEN 1 AND 720
      AND activation_max_resends BETWEEN 0 AND 20),
  CONSTRAINT identity_policy_sync_ck CHECK (sync_status IN ('PENDING','SYNCED','FAILED'))
);
COMMENT ON TABLE saas.identity_policy IS '[T] Tenant password, MFA, session and activation policy (BR-SAAS-038/039/043/045). Pushed to Keycloak; no credential here (ADR-0005).';
COMMENT ON COLUMN saas.identity_policy.mfa_extra_role_codes IS 'pii:P0 core.role codes (soft ref) that need MFA on top of the privileged roles Core reports';
COMMENT ON COLUMN saas.identity_policy.sync_error IS 'pii:P0 last error of the push to the identity provider (no user data)';
COMMENT ON COLUMN saas.identity_policy.created_by IS 'pii:P0 core.user_account.id (soft ref)';
COMMENT ON COLUMN saas.identity_policy.updated_by IS 'pii:P0 core.user_account.id (soft ref)';

-- -----------------------------------------------------------------------------
-- Identity admin actions (append-only; row-audited into audit.audit_event, BR-SAAS-085)
-- -----------------------------------------------------------------------------
CREATE TABLE saas.identity_action (
  tenant_id               uuid NOT NULL,
  id                      uuid NOT NULL DEFAULT sys.uuid_v7(),
  action                  text NOT NULL,
  target_user_account_id  uuid,                                    -- core.user_account (soft); NULL = whole tenant
  actor_user_account_id   uuid,                                    -- NULL = system (bus consumer)
  outcome                 text NOT NULL,
  detail                  jsonb NOT NULL DEFAULT '{}'::jsonb,
  occurred_at             timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT identity_action_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT identity_action_action_ck CHECK (action IN ('POLICY_PUSHED','FORCE_LOGOUT_USER','FORCE_LOGOUT_TENANT',
      'LOGOUT_EVERYWHERE','MFA_RESET','MFA_REQUIREMENT_SET','LOGIN_DISABLED','LOGIN_ENABLED',
      'LOGIN_SWITCHED_TO_EMAIL_OTP','LOGIN_RESTORED_PASSWORD','LEAVER_NO_EMAIL')),
  CONSTRAINT identity_action_outcome_ck CHECK (outcome IN ('DONE','SKIPPED','FAILED'))
);
CREATE INDEX identity_action_target_ix ON saas.identity_action (tenant_id, target_user_account_id, occurred_at DESC);
CREATE INDEX identity_action_time_ix ON saas.identity_action (tenant_id, occurred_at DESC);
COMMENT ON TABLE saas.identity_action IS '[T] Append-only log of identity actions taken in Keycloak for a tenant (US-SAAS-025/026/027/029).';
COMMENT ON COLUMN saas.identity_action.target_user_account_id IS 'pii:P0 core.user_account.id (soft ref)';
COMMENT ON COLUMN saas.identity_action.actor_user_account_id IS 'pii:P0 core.user_account.id (soft ref)';
COMMENT ON COLUMN saas.identity_action.detail IS 'pii:P0 counts, reasons and codes only; never an e-mail, code or token';

CREATE TRIGGER trg_identity_action_append_only BEFORE UPDATE OR DELETE ON saas.identity_action
  FOR EACH ROW EXECUTE FUNCTION sys.tg_forbid_change();

-- -----------------------------------------------------------------------------
-- ESS activation (one current row per user account, US-SAAS-028; R3-05: no e-mail = no activation)
-- -----------------------------------------------------------------------------
CREATE TABLE saas.ess_activation (
  tenant_id               uuid NOT NULL,
  id                      uuid NOT NULL DEFAULT sys.uuid_v7(),
  user_account_id         uuid NOT NULL,                           -- core.user_account (soft)
  identity_id             uuid,                                    -- Keycloak user id; NULL when skipped
  batch_id                uuid NOT NULL,                           -- the HR request that last touched this row
  status                  text NOT NULL,
  sent_count              int  NOT NULL DEFAULT 0,
  last_sent_at            timestamptz,
  expires_at              timestamptz,                             -- the activation link's expiry (Keycloak lifespan)
  skip_reason             text,
  requested_by            uuid,
  created_at              timestamptz NOT NULL DEFAULT now(),
  updated_at              timestamptz NOT NULL DEFAULT now(),
  version                 int NOT NULL DEFAULT 0,
  CONSTRAINT ess_activation_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT ess_activation_user_uq UNIQUE (tenant_id, user_account_id),
  CONSTRAINT ess_activation_status_ck CHECK (status IN ('SENT','ACTIVATED','SKIPPED_NO_EMAIL','SKIPPED_STATUS',
      'ALREADY_ACTIVE','FAILED')),
  -- R3-05: an activation is only ever SENT with an identity (an e-mail address on file); a skipped row has none.
  CONSTRAINT ess_activation_sent_ck CHECK (status NOT IN ('SENT','ACTIVATED') OR (identity_id IS NOT NULL
      AND sent_count >= 1 AND last_sent_at IS NOT NULL AND expires_at IS NOT NULL)),
  CONSTRAINT ess_activation_no_email_ck CHECK (status <> 'SKIPPED_NO_EMAIL' OR (sent_count = 0 AND expires_at IS NULL))
);
CREATE INDEX ess_activation_batch_ix ON saas.ess_activation (tenant_id, batch_id);
CREATE INDEX ess_activation_status_ix ON saas.ess_activation (tenant_id, status);
COMMENT ON TABLE saas.ess_activation IS '[T] ESS activation tracking (BR-SAAS-045, US-SAAS-028). The activation e-mail and its one-time link live in Keycloak; no code or e-mail here.';
COMMENT ON COLUMN saas.ess_activation.user_account_id IS 'pii:P0 core.user_account.id (soft ref)';
COMMENT ON COLUMN saas.ess_activation.identity_id IS 'pii:P0 Keycloak user id';
COMMENT ON COLUMN saas.ess_activation.skip_reason IS 'pii:P0 reason code (NO_EMAIL, STATUS_<x>, ...)';
COMMENT ON COLUMN saas.ess_activation.requested_by IS 'pii:P0 core.user_account.id (soft ref)';

-- -----------------------------------------------------------------------------
-- RLS + grants (same pattern as 001_saas.sql)
-- -----------------------------------------------------------------------------
DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['saas.identity_policy','saas.identity_action','saas.ess_activation']
  LOOP
    CALL sys.enable_tenant_rls(t::regclass);
    EXECUTE format('DROP POLICY IF EXISTS platform_all ON %s', t);
    EXECUTE format('CREATE POLICY platform_all ON %s FOR ALL TO yhrm_platform USING (true) WITH CHECK (true)', t);
  END LOOP;
END $$;

CALL sys.attach_touch_trigger('saas.identity_policy');
CALL sys.attach_touch_trigger('saas.ess_activation');

GRANT SELECT, INSERT, UPDATE ON saas.identity_policy, saas.ess_activation TO yhrm_app_saas;
GRANT SELECT, INSERT ON saas.identity_action TO yhrm_app_saas;
GRANT SELECT ON saas.identity_policy, saas.identity_action, saas.ess_activation TO yhrm_platform;
