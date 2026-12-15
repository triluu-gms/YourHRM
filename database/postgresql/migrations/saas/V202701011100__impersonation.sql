-- saas: impersonation ("view as user") inside a support grant (BR-SAAS-035, Phase 2).
--
--   * support_grant.allows_impersonation : the operator asks for it in the request, the tenant sees it in the approval
--                                          (Core workflow saas.SUPPORT_GRANT) - approving the grant is the consent.
--   * impersonation_session [T]          : one "view as" session of the grant's operator as one tenant user, inside
--                                          the grant window: read only by default (read_write only when the grant is
--                                          READ_WRITE), masked unless the grant includes sensitive data. At most one
--                                          open session per grant (partial unique index). Core reads it (SaaS pool,
--                                          RLS) on every operator request and then acts as the user, under BOTH
--                                          identities (app.user_id = the user, app.operator_id / support_grant_id =
--                                          the operator), and refuses approvals, password/MFA, pay release / payment
--                                          and signing whatever the mode.
--   Every request goes to saas.operator_access_log as access_type IMPERSONATION with impersonated_user_id.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE saas.support_grant ADD COLUMN allows_impersonation boolean NOT NULL DEFAULT false;
COMMENT ON COLUMN saas.support_grant.allows_impersonation IS
  'pii:P0 the tenant approved "view as user" in this grant (BR-SAAS-035)';

CREATE TABLE saas.impersonation_session (
  tenant_id             uuid        NOT NULL,
  id                    uuid        NOT NULL DEFAULT sys.uuid_v7(),
  support_grant_id      uuid        NOT NULL,                    -- saas.support_grant (same tenant, soft)
  operator_id           uuid        NOT NULL,
  operator_display      text        NOT NULL,
  impersonated_user_id  uuid        NOT NULL,                    -- core.user_account (soft)
  reason                text        NOT NULL,
  read_write            boolean     NOT NULL DEFAULT false,
  started_at            timestamptz NOT NULL DEFAULT now(),
  ended_at              timestamptz,
  end_reason            text,
  CONSTRAINT impersonation_session_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT impersonation_session_reason_ck CHECK (length(btrim(reason)) > 0),
  CONSTRAINT impersonation_session_end_ck
    CHECK ((ended_at IS NULL) = (end_reason IS NULL)
           AND (end_reason IS NULL OR end_reason IN ('ENDED_BY_OPERATOR','REPLACED','GRANT_CLOSED')))
);
CREATE UNIQUE INDEX impersonation_session_open_uq ON saas.impersonation_session (tenant_id, support_grant_id)
  WHERE ended_at IS NULL;
COMMENT ON TABLE saas.impersonation_session IS
  '[T] "View as user" session of a support operator inside an approved grant (BR-SAAS-035).';
COMMENT ON COLUMN saas.impersonation_session.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.impersonation_session.id IS 'pii:P0';
COMMENT ON COLUMN saas.impersonation_session.support_grant_id IS 'pii:P0';
COMMENT ON COLUMN saas.impersonation_session.operator_id IS 'pii:P1 platform operator';
COMMENT ON COLUMN saas.impersonation_session.operator_display IS 'pii:P1';
COMMENT ON COLUMN saas.impersonation_session.impersonated_user_id IS 'pii:P1 tenant user viewed as';
COMMENT ON COLUMN saas.impersonation_session.reason IS 'pii:P1';
COMMENT ON COLUMN saas.impersonation_session.read_write IS 'pii:P0 default read only';
COMMENT ON COLUMN saas.impersonation_session.started_at IS 'pii:P0';
COMMENT ON COLUMN saas.impersonation_session.ended_at IS 'pii:P0';
COMMENT ON COLUMN saas.impersonation_session.end_reason IS 'pii:P0';

CALL sys.enable_tenant_rls('saas.impersonation_session'::regclass);
CREATE POLICY platform_all ON saas.impersonation_session FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT, INSERT, UPDATE ON saas.impersonation_session TO yhrm_platform;
GRANT SELECT ON saas.impersonation_session TO yhrm_app_saas;
-- a grant revoked or expired in the tenant's context ends its open session (GRANT_CLOSED)
GRANT UPDATE (ended_at, end_reason) ON saas.impersonation_session TO yhrm_app_saas;
