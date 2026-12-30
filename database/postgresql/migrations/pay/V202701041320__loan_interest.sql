-- pay: interest-bearing employee loans (BR-PAY-091 P2, Dev4 pay-p2).
-- pay.loan keeps the principal (outstanding_amount, loan_schedule.principal_amount, unchanged); the interest of each
-- instalment is a separate row of pay.loan_interest_schedule, recovered by the run as its own deduction line (the
-- loan's interest component) so the payslip shows principal and interest apart. Methods:
--   REDUCING  interest of instalment i = principal still open from instalment i on x annual rate / 12
--   FLAT      interest of instalment i = original principal x annual rate / 12 (while the instalment is open)
-- Rates are percentages per year (6.5 = 6.5 %/year). Amounts are whole VND (HALF_UP). The taxable benefit of a
-- preferential rate below the benchmark rate is computed per instalment for information only [verify-legal]: whether
-- and how it enters taxable income is open (status report, "Can PM/BA chot").
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE pay.loan_interest_term (
  tenant_id               uuid NOT NULL,
  id                      uuid NOT NULL DEFAULT sys.uuid_v7(),
  loan_id                 uuid NOT NULL,
  interest_method         text NOT NULL,
  annual_rate_pct         numeric(7,4) NOT NULL,
  benchmark_rate_pct      numeric(7,4),
  interest_component_id   uuid NOT NULL,
  created_at              timestamptz NOT NULL DEFAULT now(),
  created_by              uuid,
  updated_at              timestamptz NOT NULL DEFAULT now(),
  updated_by              uuid,
  version                 int NOT NULL DEFAULT 0,
  CONSTRAINT loan_interest_term_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT loan_interest_term_loan_uq UNIQUE (tenant_id, loan_id),
  CONSTRAINT loan_interest_term_loan_fk FOREIGN KEY (tenant_id, loan_id) REFERENCES pay.loan (tenant_id, id),
  CONSTRAINT loan_interest_term_component_fk FOREIGN KEY (tenant_id, interest_component_id)
    REFERENCES pay.salary_component (tenant_id, id),
  CONSTRAINT loan_interest_term_method_ck CHECK (interest_method IN ('FLAT','REDUCING')),
  CONSTRAINT loan_interest_term_rate_ck CHECK (annual_rate_pct > 0 AND annual_rate_pct <= 100
    AND (benchmark_rate_pct IS NULL OR (benchmark_rate_pct >= 0 AND benchmark_rate_pct <= 100)))
);
COMMENT ON TABLE pay.loan_interest_term IS '[P2] BR-PAY-091: interest terms of a loan (one per loan).';
COMMENT ON COLUMN pay.loan_interest_term.loan_id IS 'pii:P1';
COMMENT ON COLUMN pay.loan_interest_term.interest_method IS 'pii:P1 FLAT | REDUCING';
COMMENT ON COLUMN pay.loan_interest_term.annual_rate_pct IS 'pii:P2 % per year';
COMMENT ON COLUMN pay.loan_interest_term.benchmark_rate_pct IS 'pii:P1 % per year; taxable benefit reference [verify-legal]';
COMMENT ON COLUMN pay.loan_interest_term.interest_component_id IS 'pii:P1 DEDUCTION component of the interest line';
COMMENT ON COLUMN pay.loan_interest_term.created_by IS 'pii:P1';
COMMENT ON COLUMN pay.loan_interest_term.updated_by IS 'pii:P1';
CALL sys.enable_tenant_rls('pay.loan_interest_term');
CALL sys.attach_touch_trigger('pay.loan_interest_term');
CALL audit.attach_row_audit('pay.loan_interest_term');
GRANT SELECT, INSERT, UPDATE, DELETE ON pay.loan_interest_term TO yhrm_app_pay;

CREATE TABLE pay.loan_interest_schedule (
  tenant_id         uuid NOT NULL,
  id                uuid NOT NULL DEFAULT sys.uuid_v7(),
  loan_id           uuid NOT NULL,
  installment_no    smallint NOT NULL,
  interest_amount   sys.money_amount NOT NULL,
  paid_amount       sys.money_amount NOT NULL DEFAULT 0,
  benefit_amount    sys.money_amount NOT NULL DEFAULT 0,
  status            text NOT NULL DEFAULT 'SCHEDULED',
  run_id            uuid,
  created_at        timestamptz NOT NULL DEFAULT now(),
  created_by        uuid,
  updated_at        timestamptz NOT NULL DEFAULT now(),
  updated_by        uuid,
  version           int NOT NULL DEFAULT 0,
  CONSTRAINT loan_interest_schedule_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT loan_interest_schedule_uq UNIQUE (tenant_id, loan_id, installment_no),
  CONSTRAINT loan_interest_schedule_loan_fk FOREIGN KEY (tenant_id, loan_id) REFERENCES pay.loan (tenant_id, id),
  CONSTRAINT loan_interest_schedule_amounts_ck CHECK (interest_amount >= 0 AND paid_amount >= 0
    AND paid_amount <= interest_amount AND benefit_amount >= 0),
  CONSTRAINT loan_interest_schedule_status_ck CHECK (status IN ('SCHEDULED','PAID','PARTIAL','CARRIED','WAIVED'))
);
COMMENT ON TABLE pay.loan_interest_schedule IS
  '[P2] BR-PAY-091: interest of each instalment; due month = loan_schedule.due_month of the same installment_no.';
COMMENT ON COLUMN pay.loan_interest_schedule.loan_id IS 'pii:P1';
COMMENT ON COLUMN pay.loan_interest_schedule.installment_no IS 'pii:P1';
COMMENT ON COLUMN pay.loan_interest_schedule.interest_amount IS 'pii:P2 not encrypted (X-01)';
COMMENT ON COLUMN pay.loan_interest_schedule.paid_amount IS 'pii:P2 not encrypted (X-01)';
COMMENT ON COLUMN pay.loan_interest_schedule.benefit_amount IS 'pii:P2 preferential-rate benefit, information [verify-legal]';
COMMENT ON COLUMN pay.loan_interest_schedule.status IS 'pii:P1 SCHEDULED | PAID | PARTIAL | CARRIED | WAIVED';
COMMENT ON COLUMN pay.loan_interest_schedule.run_id IS 'pii:P1 last approved run that recovered it';
COMMENT ON COLUMN pay.loan_interest_schedule.created_by IS 'pii:P1';
COMMENT ON COLUMN pay.loan_interest_schedule.updated_by IS 'pii:P1';
CALL sys.enable_tenant_rls('pay.loan_interest_schedule');
CALL sys.attach_touch_trigger('pay.loan_interest_schedule');
CALL audit.attach_row_audit('pay.loan_interest_schedule');
GRANT SELECT, INSERT, UPDATE, DELETE ON pay.loan_interest_schedule TO yhrm_app_pay;

-- interest recovered by approved runs, append-only (REVERSAL rows when the run is unlocked)
CREATE TABLE pay.loan_interest_txn (
  tenant_id      uuid NOT NULL,
  id             uuid NOT NULL DEFAULT sys.uuid_v7(),
  loan_id        uuid NOT NULL,
  txn_type       text NOT NULL,
  period_month   sys.month_date NOT NULL,
  amount         sys.money_amount NOT NULL,
  run_id         uuid NOT NULL,
  allocations    jsonb NOT NULL DEFAULT '[]',
  created_at     timestamptz NOT NULL DEFAULT now(),
  created_by     uuid,
  CONSTRAINT loan_interest_txn_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT loan_interest_txn_loan_fk FOREIGN KEY (tenant_id, loan_id) REFERENCES pay.loan (tenant_id, id),
  CONSTRAINT loan_interest_txn_type_ck CHECK (txn_type IN ('PAYROLL','REVERSAL')),
  CONSTRAINT loan_interest_txn_amount_ck CHECK (amount >= 0)
);
CREATE INDEX loan_interest_txn_run_ix ON pay.loan_interest_txn (tenant_id, run_id);
CREATE INDEX loan_interest_txn_loan_ix ON pay.loan_interest_txn (tenant_id, loan_id, created_at);
COMMENT ON TABLE pay.loan_interest_txn IS '[P2] BR-PAY-091: interest recovered per approved run (append-only).';
COMMENT ON COLUMN pay.loan_interest_txn.loan_id IS 'pii:P1';
COMMENT ON COLUMN pay.loan_interest_txn.txn_type IS 'pii:P1 PAYROLL | REVERSAL';
COMMENT ON COLUMN pay.loan_interest_txn.period_month IS 'pii:P1';
COMMENT ON COLUMN pay.loan_interest_txn.amount IS 'pii:P2 not encrypted (X-01)';
COMMENT ON COLUMN pay.loan_interest_txn.run_id IS 'pii:P1';
COMMENT ON COLUMN pay.loan_interest_txn.allocations IS 'pii:P2 [{"installmentNo": n, "amount": x}]';
COMMENT ON COLUMN pay.loan_interest_txn.created_by IS 'pii:P1';
CALL sys.enable_tenant_rls('pay.loan_interest_txn');
CALL audit.attach_row_audit('pay.loan_interest_txn');
GRANT SELECT, INSERT ON pay.loan_interest_txn TO yhrm_app_pay;
