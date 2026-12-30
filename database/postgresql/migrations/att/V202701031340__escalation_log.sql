-- att: automatic escalation of requests still pending before the attendance period closes (BR-ATT-084, T&A
-- phase 2, Dev4).
--
--   * att.escalation_log  one row per approval (Core workflow instance) T&A escalated for an attendance period: the
--                         request (leave, overtime, correction, business trip, WFH), how many approval tasks moved up
--                         (Core WorkflowService.escalateByOwner, the SLA escalation of Core P2), by the nightly job or
--                         by hand. The unique key makes the run idempotent: an approval is escalated once per period.
--                         Append-only.
-- Expand only: one new table.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE att.escalation_log (
  tenant_id             uuid NOT NULL,
  id                    uuid NOT NULL DEFAULT sys.uuid_v7(),
  period_id             uuid NOT NULL,
  legal_entity_id       uuid NOT NULL,                    -- -> core.legal_entity (soft), data scope
  subject_kind          text NOT NULL,                    -- LEAVE | OVERTIME | CORRECTION | TRIP | WFH
  subject_id            uuid NOT NULL,                    -- the T&A request (soft)
  employment_id         uuid NOT NULL,                    -- -> hr.employment (soft)
  workflow_instance_id  uuid NOT NULL,                    -- -> core.workflow_instance (soft)
  tasks_moved           int NOT NULL DEFAULT 0,           -- 0: nobody above, the assignee got an overdue notice
  pending_since         timestamptz NOT NULL,             -- when the request was filed
  triggered_by          text NOT NULL,                    -- JOB | MANUAL
  created_at            timestamptz NOT NULL DEFAULT now(),
  created_by            uuid,
  CONSTRAINT escalation_log_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT escalation_log_uq UNIQUE (tenant_id, period_id, workflow_instance_id),
  CONSTRAINT escalation_log_period_fk FOREIGN KEY (tenant_id, period_id)
    REFERENCES att.attendance_period (tenant_id, id),
  CONSTRAINT escalation_log_kind_ck CHECK (subject_kind IN ('LEAVE','OVERTIME','CORRECTION','TRIP','WFH')),
  CONSTRAINT escalation_log_trigger_ck CHECK (triggered_by IN ('JOB','MANUAL')),
  CONSTRAINT escalation_log_moved_ck CHECK (tasks_moved >= 0)
);
COMMENT ON TABLE att.escalation_log IS
  'Approvals escalated because still pending before the attendance period close (BR-ATT-084); append-only';
COMMENT ON COLUMN att.escalation_log.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.escalation_log.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.escalation_log.period_id IS 'pii:P0 attendance period';
COMMENT ON COLUMN att.escalation_log.legal_entity_id IS 'pii:P0 legal entity (soft reference)';
COMMENT ON COLUMN att.escalation_log.subject_kind IS 'pii:P0 LEAVE | OVERTIME | CORRECTION | TRIP | WFH';
COMMENT ON COLUMN att.escalation_log.subject_id IS 'pii:P0 the request (soft reference)';
COMMENT ON COLUMN att.escalation_log.employment_id IS 'pii:P1 employment (soft reference)';
COMMENT ON COLUMN att.escalation_log.workflow_instance_id IS 'pii:P0 Core workflow instance (soft reference)';
COMMENT ON COLUMN att.escalation_log.tasks_moved IS 'pii:P0 approval tasks moved to the next approver';
COMMENT ON COLUMN att.escalation_log.pending_since IS 'pii:P0 when the request was filed';
COMMENT ON COLUMN att.escalation_log.triggered_by IS 'pii:P0 JOB | MANUAL';
COMMENT ON COLUMN att.escalation_log.created_at IS 'pii:P0';
COMMENT ON COLUMN att.escalation_log.created_by IS 'pii:P1 user account (null for the job)';

CREATE OR REPLACE FUNCTION att.tg_escalation_log_guard()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' AND sys.purge_bypass(OLD.tenant_id) THEN
    RETURN OLD;                                          -- D9 tenant purge (DESIGN §3.7)
  END IF;
  RAISE EXCEPTION 'att.escalation_log is append-only (BR-ATT-084)' USING ERRCODE = '55000';
END $$;
CREATE TRIGGER trg_escalation_log_guard BEFORE UPDATE OR DELETE ON att.escalation_log
  FOR EACH ROW EXECUTE FUNCTION att.tg_escalation_log_guard();

CALL sys.enable_tenant_rls('att.escalation_log'::regclass);
CALL audit.attach_row_audit('att.escalation_log'::regclass);
GRANT SELECT, INSERT ON att.escalation_log TO yhrm_app_att;
