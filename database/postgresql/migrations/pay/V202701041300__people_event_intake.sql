-- pay: People P2 events consumed by Payroll (BR-PAY-086 P2, BR-PAY-094; Dev4 pay-p2).
-- One row per business source (reward, expense claim, cash advance, training bond, appraisal, secondment): the inbox
-- dedupes the delivery, the unique (event_type, source_key) dedupes the business fact, so a re-published event never
-- pays or deducts twice. What the event became is traceable both ways: applied_kind / applied_ref_id here, and
-- variable_input.source_type / source_ref_id (or deduction_order.source_type / source_ref_id) on the Payroll side,
-- copied to result_line.source_ref by the run.
--   people.RewardApproved               -> variable input of the reward component (REGULAR run of the target month)
--   people.ExpenseReimbursementApproved -> one variable input per reimbursed pay component
--   people.AppraisalFinalised           -> quantity input of the KPI component (only when the tenant configures one)
--   people.AdvanceDeductionRequested    -> deduction order ADVANCE (source people.AdvanceDeductionRequested)
--   people.TrainingRefundRequested      -> deduction order OTHER, recovered in the final settlement
--   people.TrainingRefundCancelled      -> the refund order is cancelled (or flagged when already recovered)
--   people.SecondmentChanged            -> recorded for the pay group review (PAY-INTEGRATE: People P2 Dev1)
-- No P3 value is ever stored (D7); amounts are P2.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE pay.people_event_intake (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  event_type       text NOT NULL,
  source_key       text NOT NULL,
  source_ref_id    uuid NOT NULL,
  employment_id    uuid,
  person_id        uuid,
  legal_entity_id  uuid,
  effective_date   date,
  target_month     sys.month_date,
  amount           sys.money_amount,
  currency_code    sys.currency_code,
  component_code   text,
  reference_no     text,
  action           text NOT NULL,
  status           text NOT NULL DEFAULT 'RECEIVED',
  pay_period_id    uuid,
  applied_kind     text,
  applied_ref_id   uuid,
  message          text,
  inbox_event_id   uuid,
  details          jsonb NOT NULL DEFAULT '{}',
  attempts         int NOT NULL DEFAULT 0,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  version          int NOT NULL DEFAULT 0,
  CONSTRAINT people_event_intake_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT people_event_intake_source_uq UNIQUE (tenant_id, event_type, source_key),
  CONSTRAINT people_event_intake_action_ck CHECK (action IN ('VARIABLE_INPUT','DEDUCTION_ORDER','CANCEL_ORDER',
    'KPI_INPUT','SECONDMENT','NONE')),
  CONSTRAINT people_event_intake_status_ck CHECK (status IN ('RECEIVED','APPLIED','PENDING','IGNORED','CANCELLED',
    'NEEDS_REVIEW','FAILED'))
);
CREATE INDEX people_event_intake_status_ix ON pay.people_event_intake (tenant_id, status, created_at);
CREATE INDEX people_event_intake_employment_ix ON pay.people_event_intake (tenant_id, employment_id, created_at);
COMMENT ON TABLE pay.people_event_intake IS '[P2] BR-PAY-086/094: People events applied to Payroll, one row per source.';
COMMENT ON COLUMN pay.people_event_intake.event_type IS 'pii:P1 people.<Event>';
COMMENT ON COLUMN pay.people_event_intake.source_key IS 'pii:P1 business dedupe key (source id[:part])';
COMMENT ON COLUMN pay.people_event_intake.source_ref_id IS 'pii:P1 soft hr: reward / claim / advance / bond / appraisal / secondment';
COMMENT ON COLUMN pay.people_event_intake.employment_id IS 'pii:P1 soft hr';
COMMENT ON COLUMN pay.people_event_intake.person_id IS 'pii:P1 soft hr';
COMMENT ON COLUMN pay.people_event_intake.legal_entity_id IS 'pii:P1 soft core';
COMMENT ON COLUMN pay.people_event_intake.effective_date IS 'pii:P1';
COMMENT ON COLUMN pay.people_event_intake.target_month IS 'pii:P1 pay month the event is paid / deducted in';
COMMENT ON COLUMN pay.people_event_intake.amount IS 'pii:P2 not encrypted (X-01)';
COMMENT ON COLUMN pay.people_event_intake.currency_code IS 'pii:P1';
COMMENT ON COLUMN pay.people_event_intake.component_code IS 'pii:P1 pay component the amount goes to';
COMMENT ON COLUMN pay.people_event_intake.reference_no IS 'pii:P1 decision / claim / advance number';
COMMENT ON COLUMN pay.people_event_intake.action IS
  'pii:P1 VARIABLE_INPUT | DEDUCTION_ORDER | CANCEL_ORDER | KPI_INPUT | SECONDMENT | NONE';
COMMENT ON COLUMN pay.people_event_intake.status IS
  'pii:P1 RECEIVED | APPLIED | PENDING (no open period yet) | IGNORED | CANCELLED | NEEDS_REVIEW | FAILED';
COMMENT ON COLUMN pay.people_event_intake.pay_period_id IS 'pii:P1 same schema, soft';
COMMENT ON COLUMN pay.people_event_intake.applied_kind IS 'pii:P1 VARIABLE_INPUT | DEDUCTION_ORDER';
COMMENT ON COLUMN pay.people_event_intake.applied_ref_id IS 'pii:P1 variable_input / deduction_order id (first one)';
COMMENT ON COLUMN pay.people_event_intake.message IS 'pii:P1 why it is pending / ignored / to review (no amount)';
COMMENT ON COLUMN pay.people_event_intake.inbox_event_id IS 'pii:P1 inbox content id of the delivery';
COMMENT ON COLUMN pay.people_event_intake.details IS 'pii:P2 minimal event facts (codes, score, items); never P3';
COMMENT ON COLUMN pay.people_event_intake.attempts IS 'pii:P1 apply attempts (PENDING retries)';
COMMENT ON COLUMN pay.people_event_intake.created_by IS 'pii:P1';
COMMENT ON COLUMN pay.people_event_intake.updated_by IS 'pii:P1';
CALL sys.enable_tenant_rls('pay.people_event_intake');
CALL sys.attach_touch_trigger('pay.people_event_intake');
CALL audit.attach_row_audit('pay.people_event_intake');
GRANT SELECT, INSERT, UPDATE ON pay.people_event_intake TO yhrm_app_pay;

-- variable inputs created from People events carry their source (traceability BR-PAY-086). Not CONCURRENTLY: the
-- Flyway migration runs in a transaction; DBA review before production with real data (decision PAY-P2-16)
-- squawk-ignore require-concurrent-index-creation
CREATE INDEX variable_input_source_ix ON pay.variable_input (tenant_id, source_type, source_ref_id)
  WHERE source_ref_id IS NOT NULL;

-- deduction orders may now come from a training refund (BR-PPL-101 -> BR-PAY-086): the CHECK is widened (the new one
-- accepts every old value), added NOT VALID and validated in V202701041301 in a transaction of its own
-- squawk-ignore ban-drop-constraint
ALTER TABLE pay.deduction_order DROP CONSTRAINT IF EXISTS deduction_order_source_ck;
ALTER TABLE pay.deduction_order ADD CONSTRAINT deduction_order_source_ck CHECK (source_type IS NULL OR source_type IN
  ('people.DisciplinaryDecision','people.AdvanceDeductionRequested','people.TrainingRefundRequested','COURT','MANUAL'))
  NOT VALID;
COMMENT ON COLUMN pay.deduction_order.source_type IS
  'pii:P1 people.DisciplinaryDecision | people.AdvanceDeductionRequested | people.TrainingRefundRequested | COURT | MANUAL';
