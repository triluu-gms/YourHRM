-- pay: salary advance requests (BR-PAY-090, Dev4 pay-p2). An employee (ESS) or C&B asks for an advance of the
-- month's pay; the request becomes a SALARY_ADVANCE loan with one instalment due in the deduction month and goes
-- through the loan approval workflow (pay.LOAN_APPROVAL). Once approved it is paid either by an OFFCYCLE run of
-- subtype ADVANCE (a variable input of the tenant's advance-pay component, target OFFCYCLE) or outside payroll
-- (cash / transfer by finance), and recovered automatically by the regular run of the deduction month (the loan
-- instalment, BR-PAY-091..093). The cap (a % of the agreed salary) is checked at request time and kept as evidence.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE pay.advance_request (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  request_no         text NOT NULL,
  employment_id      uuid NOT NULL,
  legal_entity_id    uuid NOT NULL,
  deduction_month    sys.month_date NOT NULL,
  amount             sys.money_amount NOT NULL,
  cap_amount         sys.money_amount,
  pay_channel        text NOT NULL DEFAULT 'ADVANCE_RUN',
  status             text NOT NULL DEFAULT 'PENDING_APPROVAL',
  reason             text,
  requested_by_self  boolean NOT NULL DEFAULT false,
  loan_id            uuid,
  variable_input_id  uuid,
  pay_period_id      uuid,
  paid_at            date,
  decided_at         timestamptz,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  updated_by         uuid,
  version            int NOT NULL DEFAULT 0,
  CONSTRAINT advance_request_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT advance_request_no_uq UNIQUE (tenant_id, request_no),
  CONSTRAINT advance_request_loan_fk FOREIGN KEY (tenant_id, loan_id) REFERENCES pay.loan (tenant_id, id),
  CONSTRAINT advance_request_amount_ck CHECK (amount > 0),
  CONSTRAINT advance_request_channel_ck CHECK (pay_channel IN ('ADVANCE_RUN','OUTSIDE_PAYROLL')),
  CONSTRAINT advance_request_status_ck CHECK (status IN ('PENDING_APPROVAL','APPROVED','REJECTED','CANCELLED','PAID',
    'RECOVERED'))
);
CREATE INDEX advance_request_employment_ix ON pay.advance_request (tenant_id, employment_id, deduction_month);
CREATE INDEX advance_request_le_ix ON pay.advance_request (tenant_id, legal_entity_id, status);
CREATE UNIQUE INDEX advance_request_loan_uq ON pay.advance_request (tenant_id, loan_id) WHERE loan_id IS NOT NULL;
COMMENT ON TABLE pay.advance_request IS '[P2] BR-PAY-090: salary advance requests, recovered in the regular run.';
COMMENT ON COLUMN pay.advance_request.request_no IS 'pii:P1';
COMMENT ON COLUMN pay.advance_request.employment_id IS 'pii:P1 soft hr';
COMMENT ON COLUMN pay.advance_request.legal_entity_id IS 'pii:P1 soft core (data scope)';
COMMENT ON COLUMN pay.advance_request.deduction_month IS 'pii:P1 month whose regular run recovers the advance';
COMMENT ON COLUMN pay.advance_request.amount IS 'pii:P2 not encrypted (X-01)';
COMMENT ON COLUMN pay.advance_request.cap_amount IS 'pii:P2 the cap in force when requested (evidence)';
COMMENT ON COLUMN pay.advance_request.pay_channel IS 'pii:P1 ADVANCE_RUN (OFFCYCLE subtype ADVANCE) | OUTSIDE_PAYROLL';
COMMENT ON COLUMN pay.advance_request.status IS 'pii:P1 PENDING_APPROVAL | APPROVED | REJECTED | CANCELLED | PAID | RECOVERED';
COMMENT ON COLUMN pay.advance_request.reason IS 'pii:P1 free text of the requester';
COMMENT ON COLUMN pay.advance_request.requested_by_self IS 'pii:P1 asked in ESS';
COMMENT ON COLUMN pay.advance_request.loan_id IS 'pii:P1 the SALARY_ADVANCE loan that recovers it';
COMMENT ON COLUMN pay.advance_request.variable_input_id IS 'pii:P1 same schema, soft: the OFFCYCLE advance-pay input';
COMMENT ON COLUMN pay.advance_request.pay_period_id IS 'pii:P1 same schema, soft';
COMMENT ON COLUMN pay.advance_request.paid_at IS 'pii:P1';
COMMENT ON COLUMN pay.advance_request.decided_at IS 'pii:P1';
COMMENT ON COLUMN pay.advance_request.created_by IS 'pii:P1';
COMMENT ON COLUMN pay.advance_request.updated_by IS 'pii:P1';
CALL sys.enable_tenant_rls('pay.advance_request');
CALL sys.attach_touch_trigger('pay.advance_request');
CALL audit.attach_row_audit('pay.advance_request');
GRANT SELECT, INSERT, UPDATE ON pay.advance_request TO yhrm_app_pay;
