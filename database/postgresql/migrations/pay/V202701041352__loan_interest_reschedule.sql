-- pay: interest schedule recalculated after a partial early repayment of a REDUCING-balance loan (decision
-- PAY-P2-28, BR-PAY-091 P2, Dev4 pay-p2). The repayment is spread over the open instalments in proportion to what
-- each still owes (same number of instalments, smaller amounts); the interest of every later instalment not yet
-- recovered is then recomputed on the new open principal. This append-only table keeps the schedule before and after
-- each recalculation (pay.loan_interest_schedule is also row-audited). FLAT loans are not recalculated.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE pay.loan_interest_reschedule (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  loan_id            uuid NOT NULL,
  reason             text NOT NULL,
  repayment_amount   sys.money_amount NOT NULL,
  repayment_date     date NOT NULL,
  from_month         sys.month_date NOT NULL,
  interest_before    sys.money_amount NOT NULL,
  interest_after     sys.money_amount NOT NULL,
  old_schedule       jsonb NOT NULL DEFAULT '[]',
  new_schedule       jsonb NOT NULL DEFAULT '[]',
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  CONSTRAINT loan_interest_reschedule_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT loan_interest_reschedule_loan_fk FOREIGN KEY (tenant_id, loan_id) REFERENCES pay.loan (tenant_id, id),
  CONSTRAINT loan_interest_reschedule_reason_ck CHECK (reason IN ('PREPAYMENT'))
);
CREATE INDEX loan_interest_reschedule_loan_ix ON pay.loan_interest_reschedule (tenant_id, loan_id, created_at);
COMMENT ON TABLE pay.loan_interest_reschedule IS
  '[P2] PAY-P2-28: interest schedule of a REDUCING loan before / after a partial early repayment (append-only).';
COMMENT ON COLUMN pay.loan_interest_reschedule.loan_id IS 'pii:P1';
COMMENT ON COLUMN pay.loan_interest_reschedule.reason IS 'pii:P1 PREPAYMENT';
COMMENT ON COLUMN pay.loan_interest_reschedule.repayment_amount IS 'pii:P2 not encrypted (X-01)';
COMMENT ON COLUMN pay.loan_interest_reschedule.repayment_date IS 'pii:P1';
COMMENT ON COLUMN pay.loan_interest_reschedule.from_month IS 'pii:P1 first due month recalculated';
COMMENT ON COLUMN pay.loan_interest_reschedule.interest_before IS 'pii:P2 interest of the recalculated instalments before';
COMMENT ON COLUMN pay.loan_interest_reschedule.interest_after IS 'pii:P2 interest of the recalculated instalments after';
COMMENT ON COLUMN pay.loan_interest_reschedule.old_schedule IS 'pii:P2 [{"installmentNo","interest","benefit"}]';
COMMENT ON COLUMN pay.loan_interest_reschedule.new_schedule IS 'pii:P2 [{"installmentNo","interest","benefit"}]';
COMMENT ON COLUMN pay.loan_interest_reschedule.created_by IS 'pii:P1';
CALL sys.enable_tenant_rls('pay.loan_interest_reschedule');
CALL audit.attach_row_audit('pay.loan_interest_reschedule');
GRANT SELECT, INSERT ON pay.loan_interest_reschedule TO yhrm_app_pay;
