-- saas: SSO guardrails decided by PM/BA round 2 (D-dev3-09/10/11, BR-SAAS-040/041).
--   * a connection must have had one successful test sign-in before "SSO only" can be switched on for a group;
--   * identity_action records the test sign-in, the "no local admin left" warning and the JIT link decisions
--     (SSO_LINKED / SSO_LINK_REJECTED, claim TYPE only, never its value) and their removal by a Tenant Admin.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE saas.identity_provider_config ADD COLUMN test_login_at timestamptz;
ALTER TABLE saas.identity_provider_config ADD COLUMN test_login_by uuid;
ALTER TABLE saas.identity_provider_config ADD CONSTRAINT identity_provider_config_test_login_ck
  CHECK ((test_login_at IS NULL) = (test_login_by IS NULL));
COMMENT ON COLUMN saas.identity_provider_config.test_login_at IS
  'pii:P0 Last successful test sign-in through this connection (needed before "SSO only", D-dev3-09)';
COMMENT ON COLUMN saas.identity_provider_config.test_login_by IS 'pii:P1 core.user_account who tested (soft ref)';

ALTER TABLE saas.identity_action DROP CONSTRAINT identity_action_action_ck;
ALTER TABLE saas.identity_action ADD CONSTRAINT identity_action_action_ck CHECK (action IN ('POLICY_PUSHED',
    'FORCE_LOGOUT_USER','FORCE_LOGOUT_TENANT','LOGOUT_EVERYWHERE','LOGOUT_SESSION','MFA_RESET','MFA_REQUIREMENT_SET',
    'LOGIN_DISABLED','LOGIN_ENABLED','LOGIN_SWITCHED_TO_EMAIL_OTP','LOGIN_RESTORED_PASSWORD','LEAVER_NO_EMAIL',
    'SSO_CONNECTION_PUSHED','SSO_CONNECTION_REMOVED','SSO_ONLY_SET',
    'SSO_TEST_LOGIN','SSO_NO_LOCAL_ADMIN','SSO_LINKED','SSO_LINK_REJECTED','SSO_LINK_REMOVED'));
