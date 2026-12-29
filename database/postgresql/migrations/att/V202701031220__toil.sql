-- att: time off in lieu instead of overtime pay (BR-ATT-050, P2; T&A phase 2 Dev3).
--
--   * att.overtime_request.comp_choice   'TOIL' allowed (the DDL CHECK kept PAY only for phase 1).
--   * att.overtime_result.toil_minutes   the part of paid_minutes compensated by time off (requests with
--                                        comp_choice TOIL); OT_HOURS of the Attendance Result = paid - toil (BRD §7.3 #8).
--   * att.toil_ledger                    append-only TOIL movements in minutes. A lot = employment x work date x OT
--                                        category; its remaining minutes = the sum of the rows of the lot. EARN rows
--                                        are deltas written when the day's overtime result changes (credited minutes =
--                                        TOIL minutes x the policy's ratio); TAKE (a TOIL leave), EXPIRE and TERMINATE
--                                        (PAY = handed to Payroll as OT hours of the lot's category, or FORFEIT) and
--                                        ADJUST (reason required) consume lots first-in first-out.
-- Expand only: a widened CHECK, a new column with a default, a new table.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE att.overtime_request DROP CONSTRAINT overtime_request_comp_ck;
ALTER TABLE att.overtime_request ADD CONSTRAINT overtime_request_comp_ck
  CHECK (comp_choice IN ('PAY','TOIL')) NOT VALID;
ALTER TABLE att.overtime_request VALIDATE CONSTRAINT overtime_request_comp_ck;

ALTER TABLE att.overtime_result ADD COLUMN toil_minutes int NOT NULL DEFAULT 0;
ALTER TABLE att.overtime_result ADD CONSTRAINT overtime_result_toil_ck
  CHECK (toil_minutes >= 0 AND toil_minutes <= paid_minutes) NOT VALID;
ALTER TABLE att.overtime_result VALIDATE CONSTRAINT overtime_result_toil_ck;
COMMENT ON COLUMN att.overtime_result.toil_minutes IS 'pii:P1 part of paid_minutes compensated by time off (BR-ATT-050)';

CREATE TABLE att.toil_ledger (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  employment_id      uuid NOT NULL,                       -- -> hr.employment (soft)
  legal_entity_id    uuid NOT NULL,                       -- -> core.legal_entity (soft)
  lot_work_date      date NOT NULL,                       -- the lot: overtime work date
  ot_category        text NOT NULL,                       -- the lot: OT category
  txn_type           text NOT NULL,
  quantity_min       int NOT NULL,                        -- signed credited minutes
  ot_minutes         int NOT NULL DEFAULT 0,              -- signed overtime minutes behind quantity_min
  txn_date           date NOT NULL,
  expires_on         date,                                -- lot expiry (null = never)
  action             text,                                -- EXPIRE / TERMINATE: PAY | FORFEIT
  policy_set_id      uuid,                                -- TOIL policy set applied
  leave_request_id   uuid,                                -- TAKE
  reason             text,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  CONSTRAINT toil_ledger_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT toil_ledger_set_fk FOREIGN KEY (tenant_id, policy_set_id) REFERENCES att.policy_set (tenant_id, id),
  CONSTRAINT toil_ledger_request_fk FOREIGN KEY (tenant_id, leave_request_id) REFERENCES att.leave_request (tenant_id, id),
  CONSTRAINT toil_ledger_category_ck CHECK (ot_category IN ('OT-WD','OT-RD','OT-PH','OT-WD-N','OT-RD-N','OT-PH-N')),
  CONSTRAINT toil_ledger_txn_ck CHECK (txn_type IN ('EARN','TAKE','EXPIRE','TERMINATE','ADJUST')),
  CONSTRAINT toil_ledger_sign_ck CHECK (
       txn_type IN ('EARN','ADJUST')
    OR (txn_type IN ('TAKE','EXPIRE','TERMINATE') AND quantity_min < 0)),
  CONSTRAINT toil_ledger_action_ck CHECK (
       (txn_type IN ('EXPIRE','TERMINATE') AND action IN ('PAY','FORFEIT'))
    OR (txn_type NOT IN ('EXPIRE','TERMINATE') AND action IS NULL)),
  CONSTRAINT toil_ledger_take_ck CHECK (txn_type <> 'TAKE' OR leave_request_id IS NOT NULL),
  CONSTRAINT toil_ledger_adjust_ck CHECK (txn_type <> 'ADJUST' OR reason IS NOT NULL)
);
CREATE INDEX toil_ledger_lot_ix ON att.toil_ledger (tenant_id, employment_id, lot_work_date, ot_category);
CREATE INDEX toil_ledger_payout_ix ON att.toil_ledger (tenant_id, employment_id, txn_date)
  WHERE txn_type IN ('EXPIRE','TERMINATE');
CREATE INDEX toil_ledger_expiry_ix ON att.toil_ledger (tenant_id, expires_on) WHERE txn_type = 'EARN';
CREATE INDEX toil_ledger_request_ix ON att.toil_ledger (tenant_id, leave_request_id) WHERE leave_request_id IS NOT NULL;
COMMENT ON TABLE att.toil_ledger IS 'Time off in lieu movements in minutes, lots per work date x OT category (BR-ATT-050)';
COMMENT ON COLUMN att.toil_ledger.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.toil_ledger.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.toil_ledger.employment_id IS 'pii:P1 employment';
COMMENT ON COLUMN att.toil_ledger.legal_entity_id IS 'pii:P0 legal entity';
COMMENT ON COLUMN att.toil_ledger.lot_work_date IS 'pii:P1 overtime work date of the lot';
COMMENT ON COLUMN att.toil_ledger.ot_category IS 'pii:P0 OT category of the lot';
COMMENT ON COLUMN att.toil_ledger.txn_type IS 'pii:P0 EARN | TAKE | EXPIRE | TERMINATE | ADJUST';
COMMENT ON COLUMN att.toil_ledger.quantity_min IS 'pii:P1 signed credited minutes';
COMMENT ON COLUMN att.toil_ledger.ot_minutes IS 'pii:P1 signed overtime minutes behind the credited minutes';
COMMENT ON COLUMN att.toil_ledger.txn_date IS 'pii:P1 movement date';
COMMENT ON COLUMN att.toil_ledger.expires_on IS 'pii:P1 lot expiry';
COMMENT ON COLUMN att.toil_ledger.action IS 'pii:P0 PAY | FORFEIT';
COMMENT ON COLUMN att.toil_ledger.policy_set_id IS 'pii:P0 TOIL policy set';
COMMENT ON COLUMN att.toil_ledger.leave_request_id IS 'pii:P1 TOIL leave request';
COMMENT ON COLUMN att.toil_ledger.reason IS 'pii:P1 adjustment reason';
COMMENT ON COLUMN att.toil_ledger.created_at IS 'pii:P0';
COMMENT ON COLUMN att.toil_ledger.created_by IS 'pii:P1 user account';

CALL sys.enable_tenant_rls('att.toil_ledger'::regclass);
GRANT SELECT, INSERT ON att.toil_ledger TO yhrm_app_att;
