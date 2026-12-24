-- att: legal hold of a person's attendance records after a data-subject erasure request (D-ta-int-06, T&A phase 2
-- round 2, Dev2; BR-SAAS-081, NFR-ATT-007 / VN-20).
--
--   * att.dsr_retention_hold  one row per erasure request T&A answered: the consent-based values were erased (GPS,
--                             IP, selfie photos) and the attendance records (punches, daily timesheets, leave and
--                             its ledger, SI claim data, overtime, trips / WFH, capture metadata) are kept in status
--                             RETAINED_LEGAL until retained_until (end of the statutory retention, [verify-legal]).
--                             The row is what a later retention purge reads; it carries no personal data beyond the
--                             person id. Append-only (a retried request finds its row and does not add a second).
-- Expand only: one new table.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE att.dsr_retention_hold (
  tenant_id             uuid NOT NULL,
  id                    uuid NOT NULL DEFAULT sys.uuid_v7(),
  person_id             uuid NOT NULL,                    -- -> hr.person (soft), the data subject
  request_id            uuid NOT NULL,                    -- -> saas.data_subject_request (soft)
  request_ref           text,                             -- human reference of the request
  status                text NOT NULL DEFAULT 'RETAINED_LEGAL',
  retained_until        date,                             -- null: retention end unknown (parameter missing)
  last_employment_end   date,                             -- latest end of the person's employments known to T&A
  cleared               text[] NOT NULL DEFAULT '{}',     -- columns erased
  retained              text[] NOT NULL DEFAULT '{}',     -- record groups kept
  created_at            timestamptz NOT NULL DEFAULT now(),
  created_by            uuid,
  CONSTRAINT dsr_retention_hold_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT dsr_retention_hold_request_uq UNIQUE (tenant_id, request_id),
  CONSTRAINT dsr_retention_hold_status_ck CHECK (status IN ('RETAINED_LEGAL'))
);
CREATE INDEX dsr_retention_hold_person_ix ON att.dsr_retention_hold (tenant_id, person_id);
COMMENT ON TABLE att.dsr_retention_hold IS
  'Attendance records of a person kept RETAINED_LEGAL after a DSR erasure (D-ta-int-06, NFR-ATT-007); append-only';
COMMENT ON COLUMN att.dsr_retention_hold.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.dsr_retention_hold.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.dsr_retention_hold.person_id IS 'pii:P1 person (soft reference)';
COMMENT ON COLUMN att.dsr_retention_hold.request_id IS 'pii:P0 SaaS data-subject request (soft reference)';
COMMENT ON COLUMN att.dsr_retention_hold.request_ref IS 'pii:P0 request reference';
COMMENT ON COLUMN att.dsr_retention_hold.status IS 'pii:P0 RETAINED_LEGAL';
COMMENT ON COLUMN att.dsr_retention_hold.retained_until IS 'pii:P0 end of the statutory retention [verify-legal]';
COMMENT ON COLUMN att.dsr_retention_hold.last_employment_end IS 'pii:P1 latest employment end known to T&A';
COMMENT ON COLUMN att.dsr_retention_hold.cleared IS 'pii:P0 columns erased';
COMMENT ON COLUMN att.dsr_retention_hold.retained IS 'pii:P0 record groups kept';
COMMENT ON COLUMN att.dsr_retention_hold.created_at IS 'pii:P0';
COMMENT ON COLUMN att.dsr_retention_hold.created_by IS 'pii:P1 user account (null: orchestrated by SaaS)';

CREATE OR REPLACE FUNCTION att.tg_dsr_retention_hold_guard()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' AND sys.purge_bypass(OLD.tenant_id) THEN
    RETURN OLD;                                          -- D9 tenant purge (DESIGN §3.7)
  END IF;
  RAISE EXCEPTION 'att.dsr_retention_hold is append-only (D-ta-int-06)' USING ERRCODE = '55000';
END $$;
CREATE TRIGGER trg_dsr_retention_hold_guard BEFORE UPDATE OR DELETE ON att.dsr_retention_hold
  FOR EACH ROW EXECUTE FUNCTION att.tg_dsr_retention_hold_guard();

CALL sys.enable_tenant_rls('att.dsr_retention_hold'::regclass);
CALL audit.attach_row_audit('att.dsr_retention_hold'::regclass);
GRANT SELECT, INSERT ON att.dsr_retention_hold TO yhrm_app_att;
