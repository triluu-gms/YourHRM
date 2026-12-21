-- saas: automated two-person break-glass access (BR-SAAS-036, Phase 2; P1 only recorded it after the fact).
--
--   * break_glass_request [P] : an operator asks for emergency access to named tenants during a platform incident
--                               (incident reference, reason, mode, sensitive flag, at most 4 hours); a SECOND vendor
--                               person approves (approver <> requester, CHECK) or rejects. The window starts at
--                               approval: valid_to <= valid_from + 4 h (CHECK). It ends by expiry (job), by either
--                               person, or is cancelled before approval.
--   * break_glass_access  [T] : one row per affected tenant once approved, readable by the tenant's SaaS pool under
--                               RLS: Core accepts the operator token (claim support_grant_id = request id) only while
--                               this row's window is open (SaasSupportGrants), and the tenant is told within 24 h
--                               (notify_due_at; saas.BreakGlassAccessOpened is published at approval).
--   Every access goes to saas.operator_access_log (access_type BREAK_GLASS, support_grant_id NULL,
--   operator_session_id = request id) and to the tenant's audit store; requests/decisions to the platform audit chain.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE saas.break_glass_request (
  id                    uuid        NOT NULL DEFAULT sys.uuid_v7(),
  incident_ref          text        NOT NULL,
  reason                text        NOT NULL,
  tenant_ids            uuid[]      NOT NULL,
  access_mode           text        NOT NULL DEFAULT 'READ',
  includes_sensitive    boolean     NOT NULL DEFAULT false,
  requested_hours       int         NOT NULL,
  requested_by          uuid        NOT NULL,                    -- operator id
  requested_by_display  text        NOT NULL,
  status                text        NOT NULL DEFAULT 'REQUESTED',
  decided_by            uuid,                                    -- the second vendor person
  decided_by_display    text,
  decided_at            timestamptz,
  decision_note         text,
  valid_from            timestamptz,
  valid_to              timestamptz,
  ended_at              timestamptz,
  ended_by              uuid,
  end_reason            text,
  created_at            timestamptz NOT NULL DEFAULT now(),
  updated_at            timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT break_glass_request_pk PRIMARY KEY (id),
  CONSTRAINT break_glass_request_tenants_ck CHECK (cardinality(tenant_ids) BETWEEN 1 AND 50),
  CONSTRAINT break_glass_request_mode_ck CHECK (access_mode IN ('READ','READ_WRITE')),
  CONSTRAINT break_glass_request_hours_ck CHECK (requested_hours BETWEEN 1 AND 4),
  CONSTRAINT break_glass_request_status_ck
    CHECK (status IN ('REQUESTED','APPROVED','REJECTED','CANCELLED','ENDED','EXPIRED')),
  CONSTRAINT break_glass_request_two_person_ck CHECK (decided_by IS NULL OR decided_by <> requested_by),
  CONSTRAINT break_glass_request_window_ck
    CHECK ((valid_from IS NULL) = (valid_to IS NULL)
           AND (valid_to IS NULL OR (valid_to > valid_from AND valid_to <= valid_from + interval '4 hours'))),
  CONSTRAINT break_glass_request_approved_ck
    CHECK (status NOT IN ('APPROVED','ENDED','EXPIRED') OR (decided_by IS NOT NULL AND valid_from IS NOT NULL)),
  CONSTRAINT break_glass_request_text_ck CHECK (length(btrim(incident_ref)) > 0 AND length(btrim(reason)) > 0),
  CONSTRAINT break_glass_request_end_ck
    CHECK (end_reason IS NULL OR end_reason IN ('EXPIRED','ENDED_BY_OPERATOR','ENDED_BY_APPROVER','CANCELLED'))
);
CREATE INDEX break_glass_request_open_ix ON saas.break_glass_request (valid_to) WHERE status = 'APPROVED';
CREATE INDEX break_glass_request_status_ix ON saas.break_glass_request (status, created_at);
CREATE TRIGGER trg_touch BEFORE UPDATE ON saas.break_glass_request
  FOR EACH ROW EXECUTE FUNCTION sys.tg_touch_platform();
COMMENT ON TABLE saas.break_glass_request IS
  '[P] Two-person break-glass request for a platform incident (BR-SAAS-036): requester + a different approver, <= 4 h.';
COMMENT ON COLUMN saas.break_glass_request.id IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_request.incident_ref IS 'pii:P0 incident / ticket reference';
COMMENT ON COLUMN saas.break_glass_request.reason IS 'pii:P1';
COMMENT ON COLUMN saas.break_glass_request.tenant_ids IS 'pii:P0 affected tenants';
COMMENT ON COLUMN saas.break_glass_request.access_mode IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_request.includes_sensitive IS 'pii:P0 unmask P3 (default masked)';
COMMENT ON COLUMN saas.break_glass_request.requested_hours IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_request.requested_by IS 'pii:P1 operator id';
COMMENT ON COLUMN saas.break_glass_request.requested_by_display IS 'pii:P1 operator name shown to tenants';
COMMENT ON COLUMN saas.break_glass_request.status IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_request.decided_by IS 'pii:P1 operator id of the second person';
COMMENT ON COLUMN saas.break_glass_request.decided_by_display IS 'pii:P1';
COMMENT ON COLUMN saas.break_glass_request.decided_at IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_request.decision_note IS 'pii:P1';
COMMENT ON COLUMN saas.break_glass_request.valid_from IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_request.valid_to IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_request.ended_at IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_request.ended_by IS 'pii:P1 operator id';
COMMENT ON COLUMN saas.break_glass_request.end_reason IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_request.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_request.updated_at IS 'pii:P0';

CREATE TABLE saas.break_glass_access (
  tenant_id           uuid        NOT NULL,
  id                  uuid        NOT NULL DEFAULT sys.uuid_v7(),
  request_id          uuid        NOT NULL,                      -- saas.break_glass_request (platform, soft)
  operator_id         uuid        NOT NULL,
  operator_display    text        NOT NULL,
  approved_by         uuid        NOT NULL,
  incident_ref        text        NOT NULL,
  reason              text        NOT NULL,
  access_mode         text        NOT NULL,
  includes_sensitive  boolean     NOT NULL,
  valid_from          timestamptz NOT NULL,
  valid_to            timestamptz NOT NULL,
  status              text        NOT NULL DEFAULT 'OPEN',
  first_used_at       timestamptz,
  ended_at            timestamptz,
  end_reason          text,
  notify_due_at       timestamptz NOT NULL,
  notified_at         timestamptz,
  session_summary     jsonb,
  CONSTRAINT break_glass_access_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT break_glass_access_request_uq UNIQUE (tenant_id, request_id),
  CONSTRAINT break_glass_access_mode_ck CHECK (access_mode IN ('READ','READ_WRITE')),
  CONSTRAINT break_glass_access_status_ck CHECK (status IN ('OPEN','ENDED')),
  CONSTRAINT break_glass_access_window_ck
    CHECK (valid_to > valid_from AND valid_to <= valid_from + interval '4 hours'),
  CONSTRAINT break_glass_access_two_person_ck CHECK (approved_by <> operator_id),
  CONSTRAINT break_glass_access_notify_ck CHECK (notify_due_at <= valid_from + interval '24 hours')
);
CREATE INDEX break_glass_access_open_ix ON saas.break_glass_access (valid_to) WHERE status = 'OPEN';
COMMENT ON TABLE saas.break_glass_access IS
  '[T] Approved break-glass access to one tenant (BR-SAAS-036): the window Core accepts the operator token in, and the '
  'tenant notification deadline (24 h).';
COMMENT ON COLUMN saas.break_glass_access.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_access.id IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_access.request_id IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_access.operator_id IS 'pii:P1 operator id';
COMMENT ON COLUMN saas.break_glass_access.operator_display IS 'pii:P1';
COMMENT ON COLUMN saas.break_glass_access.approved_by IS 'pii:P1 operator id of the second person';
COMMENT ON COLUMN saas.break_glass_access.incident_ref IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_access.reason IS 'pii:P1';
COMMENT ON COLUMN saas.break_glass_access.access_mode IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_access.includes_sensitive IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_access.valid_from IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_access.valid_to IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_access.status IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_access.first_used_at IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_access.ended_at IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_access.end_reason IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_access.notify_due_at IS 'pii:P0 latest time the tenant must be told (24 h)';
COMMENT ON COLUMN saas.break_glass_access.notified_at IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_access.session_summary IS 'pii:P0 counts only';

CALL sys.enable_tenant_rls('saas.break_glass_access'::regclass);
CREATE POLICY platform_all ON saas.break_glass_access FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);

GRANT SELECT, INSERT, UPDATE ON saas.break_glass_request TO yhrm_platform;
GRANT SELECT, INSERT, UPDATE ON saas.break_glass_access TO yhrm_platform;
GRANT SELECT ON saas.break_glass_access TO yhrm_app_saas;
GRANT UPDATE (first_used_at) ON saas.break_glass_access TO yhrm_app_saas;
