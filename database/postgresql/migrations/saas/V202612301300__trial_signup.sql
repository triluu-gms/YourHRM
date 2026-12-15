-- saas: self-service trial sign-up and trial expiry (BR-SAAS-004/005, Phase 2).
--   * saas.trial_campaign [P]: trial length, trial edition (plan version), employee limit and purge delay per
--     marketing campaign; one default campaign.
--   * saas.signup_request [P]: an anonymous sign-up: e-mail OTP (hash only, attempts, expiry), MST format check,
--     duplicate detection outcome, the tenant it became. Not tenant-scoped: it exists before the tenant does.
--   * saas.trial_tenant [T]: the trial dates of a provisioned trial tenant (ends, expired, purge due, converted).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE saas.trial_campaign (
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  code               text        NOT NULL,
  name               text        NOT NULL,
  plan_version_id    uuid        NOT NULL,
  trial_days         int         NOT NULL DEFAULT 30,
  employee_limit     int,
  purge_after_days   int         NOT NULL DEFAULT 30,
  is_default         boolean     NOT NULL DEFAULT false,
  is_active          boolean     NOT NULL DEFAULT true,
  valid_from         date        NOT NULL DEFAULT current_date,
  valid_to           date,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  CONSTRAINT trial_campaign_pk PRIMARY KEY (id),
  CONSTRAINT trial_campaign_code_uq UNIQUE (code),
  CONSTRAINT trial_campaign_plan_fk FOREIGN KEY (plan_version_id) REFERENCES saas.plan_version (id),
  CONSTRAINT trial_campaign_days_ck CHECK (trial_days BETWEEN 1 AND 180),
  CONSTRAINT trial_campaign_purge_ck CHECK (purge_after_days BETWEEN 1 AND 365),
  CONSTRAINT trial_campaign_limit_ck CHECK (employee_limit IS NULL OR employee_limit > 0),
  CONSTRAINT trial_campaign_code_ck CHECK (code ~ '^[A-Z][A-Z0-9_-]{1,30}$'),
  CONSTRAINT trial_campaign_period_ck CHECK (valid_to IS NULL OR valid_to > valid_from)
);
CREATE UNIQUE INDEX trial_campaign_default_uq ON saas.trial_campaign (is_default) WHERE is_default AND is_active;
COMMENT ON TABLE saas.trial_campaign IS '[P] Trial terms per campaign (BR-SAAS-005).';
COMMENT ON COLUMN saas.trial_campaign.code IS 'pii:P0';
COMMENT ON COLUMN saas.trial_campaign.name IS 'pii:P0';
COMMENT ON COLUMN saas.trial_campaign.plan_version_id IS 'pii:P0 trial edition';
COMMENT ON COLUMN saas.trial_campaign.trial_days IS 'pii:P0';
COMMENT ON COLUMN saas.trial_campaign.employee_limit IS 'pii:P0 limit.employees of the trial (TRIAL entitlement)';
COMMENT ON COLUMN saas.trial_campaign.purge_after_days IS 'pii:P0 days after expiry before the tenant is offboarded';
COMMENT ON COLUMN saas.trial_campaign.created_by IS 'pii:P1 platform operator id';

CREATE TABLE saas.signup_request (
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  email              text        NOT NULL,
  email_domain       text        NOT NULL,
  phone              text,
  full_name          text        NOT NULL,
  company_name       text        NOT NULL,
  tax_code           text        NOT NULL,
  campaign_code      text        NOT NULL,
  sample_data        boolean     NOT NULL DEFAULT false,
  otp_hash           text,
  otp_expires_at     timestamptz,
  otp_attempts       int         NOT NULL DEFAULT 0,
  status             text        NOT NULL DEFAULT 'PENDING_OTP',
  duplicate_reason   text,
  duplicate_tenant_id uuid,                                -- -> saas.tenant (soft)
  tenant_id          uuid,                                 -- the provisioned tenant (soft)
  error              text,
  client_ip          inet,
  created_at         timestamptz NOT NULL DEFAULT now(),
  verified_at        timestamptz,
  decided_by         uuid,
  CONSTRAINT signup_request_pk PRIMARY KEY (id),
  CONSTRAINT signup_request_status_ck CHECK (status IN ('PENDING_OTP', 'REVIEW', 'PROVISIONED', 'REJECTED',
                                                        'EXPIRED', 'FAILED')),
  CONSTRAINT signup_request_tax_code_ck CHECK (tax_code ~ '^[0-9]{10}(-[0-9]{3})?$|^[0-9]{12}$')
);
CREATE INDEX signup_request_email_ix ON saas.signup_request (lower(email), created_at);
CREATE INDEX signup_request_tax_ix ON saas.signup_request (tax_code);
CREATE INDEX signup_request_status_ix ON saas.signup_request (status, created_at);
COMMENT ON TABLE saas.signup_request IS
  '[P] Self-service trial sign-ups (BR-SAAS-004): OTP proof, MST check, duplicate detection, resulting tenant.';
COMMENT ON COLUMN saas.signup_request.email IS 'pii:P2 work e-mail of the person signing up';
COMMENT ON COLUMN saas.signup_request.email_domain IS 'pii:P1';
COMMENT ON COLUMN saas.signup_request.phone IS 'pii:P2';
COMMENT ON COLUMN saas.signup_request.full_name IS 'pii:P2';
COMMENT ON COLUMN saas.signup_request.company_name IS 'pii:P0';
COMMENT ON COLUMN saas.signup_request.tax_code IS 'pii:P0 MST of the organisation';
COMMENT ON COLUMN saas.signup_request.campaign_code IS 'pii:P0';
COMMENT ON COLUMN saas.signup_request.sample_data IS 'pii:P0 sample data asked for';
COMMENT ON COLUMN saas.signup_request.otp_hash IS 'pii:P0 sha-256 of id:code, cleared once used';
COMMENT ON COLUMN saas.signup_request.otp_expires_at IS 'pii:P0';
COMMENT ON COLUMN saas.signup_request.otp_attempts IS 'pii:P0';
COMMENT ON COLUMN saas.signup_request.status IS 'pii:P0 PENDING_OTP | REVIEW | PROVISIONED | REJECTED | EXPIRED | FAILED';
COMMENT ON COLUMN saas.signup_request.duplicate_reason IS 'pii:P0 why the sign-up waits for review';
COMMENT ON COLUMN saas.signup_request.duplicate_tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.signup_request.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.signup_request.error IS 'pii:P0';
COMMENT ON COLUMN saas.signup_request.client_ip IS 'pii:P1 rate limiting / abuse';
COMMENT ON COLUMN saas.signup_request.decided_by IS 'pii:P1 platform operator id of a review decision';

CREATE TABLE saas.trial_tenant (
  tenant_id          uuid        NOT NULL,
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  campaign_code      text        NOT NULL,
  signup_request_id  uuid,
  trial_ends_on      date        NOT NULL,                 -- last trial day
  expired_on         date,
  purge_on           date,
  converted_at       timestamptz,
  created_at         timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT trial_tenant_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT trial_tenant_uq UNIQUE (tenant_id)
);
COMMENT ON TABLE saas.trial_tenant IS '[T] Trial dates of a self-service trial tenant (BR-SAAS-005).';
COMMENT ON COLUMN saas.trial_tenant.campaign_code IS 'pii:P0';
COMMENT ON COLUMN saas.trial_tenant.signup_request_id IS 'pii:P0';
COMMENT ON COLUMN saas.trial_tenant.trial_ends_on IS 'pii:P0';
COMMENT ON COLUMN saas.trial_tenant.expired_on IS 'pii:P0 the day it became read-only';
COMMENT ON COLUMN saas.trial_tenant.purge_on IS 'pii:P0 the day offboarding (TERMINATING) starts unless converted';
COMMENT ON COLUMN saas.trial_tenant.converted_at IS 'pii:P0 converted to a paid plan';
CALL sys.enable_tenant_rls('saas.trial_tenant');
CREATE POLICY platform_all ON saas.trial_tenant FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);

GRANT SELECT, INSERT, UPDATE ON saas.trial_campaign, saas.signup_request, saas.trial_tenant TO yhrm_platform;
GRANT SELECT ON saas.trial_tenant TO yhrm_app_saas;
