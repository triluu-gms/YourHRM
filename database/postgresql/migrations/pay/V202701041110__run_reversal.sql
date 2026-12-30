-- pay: reversal of a paid payroll run (BR-PAY-079, Payroll phase 2, Dev2).
--
--   * pay.run_reversal  the request to reverse a PAID or CLOSED run (e.g. paid to the wrong bank), approved by a
--                       second person in Core's workflow (pay.RUN_REVERSAL; the requester never decides). Applying
--                       it creates the reversal run - a CORRECTION run, subtype REVERSAL, payroll_run.reverses_run_id
--                       = the original - whose results are the original's with the sign changed, approves it, posts
--                       it (year-to-date balances, PIT withholding of the tax month, SI history restored to what it
--                       was before the original) and moves the original to REVERSED. Nothing is deleted: the original,
--                       its results and postings stay; the reversal is a second, opposite set of rows.
-- Expand only: one new table.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE pay.run_reversal (
  tenant_id             uuid NOT NULL,
  id                    uuid NOT NULL DEFAULT sys.uuid_v7(),
  original_run_id       uuid NOT NULL,
  reversal_run_id       uuid,                               -- the CORRECTION / REVERSAL run, once applied
  legal_entity_id       uuid NOT NULL,                      -- soft core (data scope)
  reason                text NOT NULL,
  requested_by          uuid NOT NULL,
  requested_at          timestamptz NOT NULL DEFAULT now(),
  workflow_instance_id  uuid,                               -- soft core.workflow_instance
  status                text NOT NULL DEFAULT 'PENDING',    -- PENDING | APPLIED | REJECTED | WITHDRAWN | FAILED
  decided_by            uuid,
  decided_at            timestamptz,
  failure               text,
  created_at            timestamptz NOT NULL DEFAULT now(),
  created_by            uuid,
  updated_at            timestamptz NOT NULL DEFAULT now(),
  updated_by            uuid,
  version               int NOT NULL DEFAULT 0,
  CONSTRAINT run_reversal_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT run_reversal_original_fk FOREIGN KEY (tenant_id, original_run_id)
    REFERENCES pay.payroll_run (tenant_id, id),
  CONSTRAINT run_reversal_reversal_fk FOREIGN KEY (tenant_id, reversal_run_id)
    REFERENCES pay.payroll_run (tenant_id, id),
  CONSTRAINT run_reversal_status_ck CHECK (status IN ('PENDING','APPLIED','REJECTED','WITHDRAWN','FAILED')),
  CONSTRAINT run_reversal_reason_ck CHECK (btrim(reason) <> ''),
  -- four eyes: an applied reversal was decided by someone other than the requester
  CONSTRAINT run_reversal_applied_ck CHECK (status <> 'APPLIED'
    OR (reversal_run_id IS NOT NULL AND decided_by IS NOT NULL AND decided_at IS NOT NULL
        AND decided_by <> requested_by)),
  CONSTRAINT run_reversal_distinct_ck CHECK (reversal_run_id IS NULL OR reversal_run_id <> original_run_id)
);
CREATE UNIQUE INDEX run_reversal_open_uq ON pay.run_reversal (tenant_id, original_run_id)
  WHERE status IN ('PENDING','APPLIED');
CREATE INDEX run_reversal_le_ix ON pay.run_reversal (tenant_id, legal_entity_id, status);
COMMENT ON TABLE pay.run_reversal IS
  'BR-PAY-079: reversal of a PAID / CLOSED run through a CORRECTION run with opposite results; second approval';
COMMENT ON COLUMN pay.run_reversal.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.run_reversal.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.run_reversal.original_run_id IS 'pii:P0 the reversed run';
COMMENT ON COLUMN pay.run_reversal.reversal_run_id IS 'pii:P0 the CORRECTION / REVERSAL run';
COMMENT ON COLUMN pay.run_reversal.legal_entity_id IS 'pii:P0 legal entity (soft reference)';
COMMENT ON COLUMN pay.run_reversal.reason IS 'pii:P1 why the run is reversed';
COMMENT ON COLUMN pay.run_reversal.requested_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.run_reversal.requested_at IS 'pii:P0';
COMMENT ON COLUMN pay.run_reversal.workflow_instance_id IS 'pii:P0 Core workflow instance (soft reference)';
COMMENT ON COLUMN pay.run_reversal.status IS 'pii:P0 PENDING | APPLIED | REJECTED | WITHDRAWN | FAILED';
COMMENT ON COLUMN pay.run_reversal.decided_by IS 'pii:P1 user account of the second approver';
COMMENT ON COLUMN pay.run_reversal.decided_at IS 'pii:P0';
COMMENT ON COLUMN pay.run_reversal.failure IS 'pii:P1 why applying failed';
COMMENT ON COLUMN pay.run_reversal.created_at IS 'pii:P0';
COMMENT ON COLUMN pay.run_reversal.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.run_reversal.updated_at IS 'pii:P0';
COMMENT ON COLUMN pay.run_reversal.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.run_reversal.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('pay.run_reversal'::regclass);
CALL sys.attach_touch_trigger('pay.run_reversal'::regclass);
CALL audit.attach_row_audit('pay.run_reversal'::regclass);
GRANT SELECT, INSERT, UPDATE ON pay.run_reversal TO yhrm_app_pay;
