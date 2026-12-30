-- att: cancelling or shortening an APPROVED leave (BR-ATT-066, T&A phase 2, Dev4).
--
--   * att.leave_cancellation  one row per cancel / shorten of an approved leave request: who, why, the dates and the
--                             duration before and after, the days given back to the balance (CANCEL ledger rows,
--                             BR-ATT-068) and whether a day lay in a LOCKED attendance period (the change then reaches
--                             Payroll as a retro delta through att.retro_request, BR-ATT-071). The request row itself
--                             is updated (status CANCELLED, or a new end date / end part / duration); this table keeps
--                             what it was. Append-only.
-- Expand only: one new table.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE att.leave_cancellation (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  leave_request_id   uuid NOT NULL,
  employment_id      uuid NOT NULL,                       -- -> hr.employment (soft)
  legal_entity_id    uuid NOT NULL,                       -- -> core.legal_entity (soft)
  action             text NOT NULL,                       -- CANCEL | SHORTEN
  actor_role         text NOT NULL,                       -- EMPLOYEE (before the start date) | HR (any time)
  reason             text NOT NULL,
  old_end_date       date NOT NULL,
  old_end_part       text NOT NULL,
  new_end_date       date,                                -- SHORTEN only
  new_end_part       text,                                -- SHORTEN only
  old_duration_days  numeric(9,4) NOT NULL,
  new_duration_days  numeric(9,4) NOT NULL,               -- 0 for CANCEL
  refunded_days      numeric(9,4) NOT NULL DEFAULT 0,     -- CANCEL ledger rows written (balance-tracked types)
  retro              boolean NOT NULL DEFAULT false,      -- a released day lay in a LOCKED period
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  CONSTRAINT leave_cancellation_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT leave_cancellation_request_fk FOREIGN KEY (tenant_id, leave_request_id)
    REFERENCES att.leave_request (tenant_id, id),
  CONSTRAINT leave_cancellation_action_ck CHECK (action IN ('CANCEL','SHORTEN')),
  CONSTRAINT leave_cancellation_role_ck CHECK (actor_role IN ('EMPLOYEE','HR')),
  CONSTRAINT leave_cancellation_reason_ck CHECK (length(btrim(reason)) BETWEEN 1 AND 1000),
  CONSTRAINT leave_cancellation_parts_ck CHECK (old_end_part IN ('FULL','AM','PM')
    AND (new_end_part IS NULL OR new_end_part IN ('FULL','AM','PM'))),
  CONSTRAINT leave_cancellation_shorten_ck CHECK ((action = 'SHORTEN') = (new_end_date IS NOT NULL)
    AND (new_end_date IS NULL OR new_end_date <= old_end_date)),
  CONSTRAINT leave_cancellation_duration_ck CHECK (old_duration_days >= 0 AND new_duration_days >= 0
    AND new_duration_days <= old_duration_days AND refunded_days >= 0)
);
CREATE INDEX leave_cancellation_request_ix ON att.leave_cancellation (tenant_id, leave_request_id);
COMMENT ON TABLE att.leave_cancellation IS
  'Cancel / shorten of an approved leave (BR-ATT-066): before and after, days refunded, retro flag; append-only';
COMMENT ON COLUMN att.leave_cancellation.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.leave_cancellation.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.leave_cancellation.leave_request_id IS 'pii:P0 the approved leave request changed';
COMMENT ON COLUMN att.leave_cancellation.employment_id IS 'pii:P1 employment (soft reference)';
COMMENT ON COLUMN att.leave_cancellation.legal_entity_id IS 'pii:P0 legal entity (soft reference)';
COMMENT ON COLUMN att.leave_cancellation.action IS 'pii:P0 CANCEL | SHORTEN';
COMMENT ON COLUMN att.leave_cancellation.actor_role IS 'pii:P0 EMPLOYEE (only before the start date) | HR (any time)';
COMMENT ON COLUMN att.leave_cancellation.reason IS 'pii:P1 why the leave was cancelled or shortened (required)';
COMMENT ON COLUMN att.leave_cancellation.old_end_date IS 'pii:P1 end date before the change';
COMMENT ON COLUMN att.leave_cancellation.old_end_part IS 'pii:P0 end part before the change';
COMMENT ON COLUMN att.leave_cancellation.new_end_date IS 'pii:P1 new end date (SHORTEN)';
COMMENT ON COLUMN att.leave_cancellation.new_end_part IS 'pii:P0 new end part (SHORTEN)';
COMMENT ON COLUMN att.leave_cancellation.old_duration_days IS 'pii:P1 duration before the change';
COMMENT ON COLUMN att.leave_cancellation.new_duration_days IS 'pii:P1 duration after the change (0 = cancelled)';
COMMENT ON COLUMN att.leave_cancellation.refunded_days IS 'pii:P1 days given back to the balance (CANCEL ledger rows)';
COMMENT ON COLUMN att.leave_cancellation.retro IS 'pii:P0 a released day lay in a LOCKED period (retro delta, BR-ATT-071)';
COMMENT ON COLUMN att.leave_cancellation.created_at IS 'pii:P0';
COMMENT ON COLUMN att.leave_cancellation.created_by IS 'pii:P1 user account';

CREATE OR REPLACE FUNCTION att.tg_leave_cancellation_guard()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' AND sys.purge_bypass(OLD.tenant_id) THEN
    RETURN OLD;                                          -- D9 tenant purge (DESIGN §3.7)
  END IF;
  RAISE EXCEPTION 'att.leave_cancellation is append-only (BR-ATT-066)' USING ERRCODE = '55000';
END $$;
CREATE TRIGGER trg_leave_cancellation_guard BEFORE UPDATE OR DELETE ON att.leave_cancellation
  FOR EACH ROW EXECUTE FUNCTION att.tg_leave_cancellation_guard();

CALL sys.enable_tenant_rls('att.leave_cancellation'::regclass);
CALL audit.attach_row_audit('att.leave_cancellation'::regclass);
GRANT SELECT, INSERT ON att.leave_cancellation TO yhrm_app_att;
