-- ESS self-service gaps found by the frontend wave (2026-12-09):
--   * release_notice_ack [T]: a tenant user's acknowledgement of a release / maintenance notice (US-SAAS-073), so the
--     banner stays dismissed on every device instead of in one browser.
--   * identity_action: action LOGOUT_SESSION (one of my own sessions ended).
SET lock_timeout = '3s';

CREATE TABLE saas.release_notice_ack (
  tenant_id        uuid        NOT NULL,
  id               uuid        NOT NULL DEFAULT sys.uuid_v7(),
  notice_id        uuid        NOT NULL,                     -- -> saas.release_notice [G] (soft: global table)
  user_account_id  uuid        NOT NULL,                     -- -> core.user_account (soft)
  acknowledged_at  timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT release_notice_ack_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT release_notice_ack_uq UNIQUE (tenant_id, user_account_id, notice_id)
);
COMMENT ON TABLE saas.release_notice_ack IS
  '[T] A tenant user acknowledged a published release / maintenance notice (US-SAAS-073); append-only.';
COMMENT ON COLUMN saas.release_notice_ack.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.release_notice_ack.id IS 'pii:P0';
COMMENT ON COLUMN saas.release_notice_ack.notice_id IS 'pii:P0';
COMMENT ON COLUMN saas.release_notice_ack.user_account_id IS 'pii:P1 core.user_account (soft)';
COMMENT ON COLUMN saas.release_notice_ack.acknowledged_at IS 'pii:P0';

CALL sys.enable_tenant_rls('saas.release_notice_ack'::regclass);
CREATE POLICY platform_all ON saas.release_notice_ack FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT, INSERT ON saas.release_notice_ack TO yhrm_app_saas;
GRANT SELECT ON saas.release_notice_ack TO yhrm_platform;

--   * identity_action: a user ending one of their own sessions (US-SAAS-054 "my sessions").
ALTER TABLE saas.identity_action DROP CONSTRAINT identity_action_action_ck;
ALTER TABLE saas.identity_action ADD CONSTRAINT identity_action_action_ck CHECK (action IN ('POLICY_PUSHED',
    'FORCE_LOGOUT_USER','FORCE_LOGOUT_TENANT','LOGOUT_EVERYWHERE','LOGOUT_SESSION','MFA_RESET','MFA_REQUIREMENT_SET',
    'LOGIN_DISABLED','LOGIN_ENABLED','LOGIN_SWITCHED_TO_EMAIL_OTP','LOGIN_RESTORED_PASSWORD','LEAVER_NO_EMAIL'));
