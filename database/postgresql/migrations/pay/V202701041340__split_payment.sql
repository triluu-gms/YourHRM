-- pay: split pay-out over several accounts and cash (BR-PAY-111, Dev4 pay-p2).
-- The account split (FIXED amount / PERCENT, then REMAINDER) is the employee's People bank-account setting
-- (hr.bank_account.split_type / split_value / priority), read through PayeeBankAccounts at generation. Payroll owns
-- the payment method: an employment paid fully in cash, or a cash part (fixed amount or % of the net) with the rest
-- by transfer (pay.payment_method, Pattern A, one ACTIVE method per employment at any date; none = transfer only).
-- The cash part of each payee of a run's generation is a pay.split_payment_cash row (the cash pay list), paid and
-- signed for outside the bank file.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE pay.payment_method (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  employment_id    uuid NOT NULL,
  legal_entity_id  uuid NOT NULL,
  method           text NOT NULL,
  cash_type        text,
  cash_value       numeric(19,4),
  valid_from       date NOT NULL,
  valid_to         date,
  valid_during     daterange GENERATED ALWAYS AS (daterange(valid_from, valid_to, '[)')) STORED,
  reason           text,
  status           text NOT NULL DEFAULT 'ACTIVE',
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  version          int NOT NULL DEFAULT 0,
  CONSTRAINT payment_method_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT payment_method_method_ck CHECK (method IN ('TRANSFER','CASH','MIXED')),
  CONSTRAINT payment_method_cash_ck CHECK (
       (method = 'MIXED' AND cash_type IN ('FIXED','PERCENT') AND cash_value > 0
          AND (cash_type <> 'PERCENT' OR cash_value < 100))
    OR (method <> 'MIXED' AND cash_type IS NULL AND cash_value IS NULL)),
  CONSTRAINT payment_method_period_ck CHECK (valid_to IS NULL OR valid_to > valid_from),
  CONSTRAINT payment_method_status_ck CHECK (status IN ('ACTIVE','CANCELLED')),
  CONSTRAINT payment_method_period_ex EXCLUDE USING gist
    (tenant_id WITH =, employment_id WITH =, valid_during WITH &&) WHERE (status = 'ACTIVE')
);
CREATE INDEX payment_method_le_ix ON pay.payment_method (tenant_id, legal_entity_id, status);
COMMENT ON TABLE pay.payment_method IS '[P2] BR-PAY-111: how an employment is paid (transfer / cash / mixed).';
COMMENT ON COLUMN pay.payment_method.employment_id IS 'pii:P1 soft hr';
COMMENT ON COLUMN pay.payment_method.legal_entity_id IS 'pii:P1 soft core (data scope)';
COMMENT ON COLUMN pay.payment_method.method IS 'pii:P1 TRANSFER | CASH | MIXED (cash part + transfer)';
COMMENT ON COLUMN pay.payment_method.cash_type IS 'pii:P1 MIXED: FIXED (VND) | PERCENT (of the net)';
COMMENT ON COLUMN pay.payment_method.cash_value IS 'pii:P2 MIXED: the cash amount or percentage';
COMMENT ON COLUMN pay.payment_method.valid_from IS 'pii:P1';
COMMENT ON COLUMN pay.payment_method.valid_to IS 'pii:P1 exclusive';
COMMENT ON COLUMN pay.payment_method.valid_during IS 'pii:P1 generated';
COMMENT ON COLUMN pay.payment_method.reason IS 'pii:P1 e.g. no bank account, employee request';
COMMENT ON COLUMN pay.payment_method.status IS 'pii:P1 ACTIVE | CANCELLED';
COMMENT ON COLUMN pay.payment_method.created_by IS 'pii:P1';
COMMENT ON COLUMN pay.payment_method.updated_by IS 'pii:P1';
CALL sys.enable_tenant_rls('pay.payment_method');
CALL sys.attach_touch_trigger('pay.payment_method');
CALL audit.attach_row_audit('pay.payment_method');
GRANT SELECT, INSERT, UPDATE ON pay.payment_method TO yhrm_app_pay;

CREATE TABLE pay.split_payment_cash (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  run_id           uuid NOT NULL,
  generation       smallint NOT NULL,
  run_employee_id  uuid NOT NULL,
  employment_id    uuid NOT NULL,
  person_id        uuid,
  employee_no      text,
  payee_name       text NOT NULL,
  amount           sys.money_amount NOT NULL,
  currency_code    sys.currency_code NOT NULL DEFAULT 'VND',
  status           text NOT NULL DEFAULT 'PENDING',
  paid_at          timestamptz,
  paid_by          uuid,
  receipt_no       text,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  version          int NOT NULL DEFAULT 0,
  CONSTRAINT split_payment_cash_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT split_payment_cash_run_fk FOREIGN KEY (tenant_id, run_id) REFERENCES pay.payroll_run (tenant_id, id),
  CONSTRAINT split_payment_cash_amount_ck CHECK (amount > 0),
  CONSTRAINT split_payment_cash_status_ck CHECK (status IN ('PENDING','PAID','CANCELLED')),
  CONSTRAINT split_payment_cash_paid_ck CHECK ((status = 'PAID') = (paid_at IS NOT NULL))
);
CREATE INDEX split_payment_cash_run_ix ON pay.split_payment_cash (tenant_id, run_id, generation);
COMMENT ON TABLE pay.split_payment_cash IS '[P2] BR-PAY-111: cash part of each payee of a run generation.';
COMMENT ON COLUMN pay.split_payment_cash.run_id IS 'pii:P1';
COMMENT ON COLUMN pay.split_payment_cash.generation IS 'pii:P1 bank file generation it belongs to';
COMMENT ON COLUMN pay.split_payment_cash.run_employee_id IS 'pii:P1 same schema, soft';
COMMENT ON COLUMN pay.split_payment_cash.employment_id IS 'pii:P1 soft hr';
COMMENT ON COLUMN pay.split_payment_cash.person_id IS 'pii:P1 soft hr';
COMMENT ON COLUMN pay.split_payment_cash.employee_no IS 'pii:P1';
COMMENT ON COLUMN pay.split_payment_cash.payee_name IS 'pii:P1';
COMMENT ON COLUMN pay.split_payment_cash.amount IS 'pii:P2 not encrypted (X-01)';
COMMENT ON COLUMN pay.split_payment_cash.currency_code IS 'pii:P1';
COMMENT ON COLUMN pay.split_payment_cash.status IS 'pii:P1 PENDING | PAID | CANCELLED (replaced by a regeneration)';
COMMENT ON COLUMN pay.split_payment_cash.paid_at IS 'pii:P1';
COMMENT ON COLUMN pay.split_payment_cash.paid_by IS 'pii:P1';
COMMENT ON COLUMN pay.split_payment_cash.receipt_no IS 'pii:P1 cash voucher / signature sheet number';
COMMENT ON COLUMN pay.split_payment_cash.created_by IS 'pii:P1';
COMMENT ON COLUMN pay.split_payment_cash.updated_by IS 'pii:P1';
CALL sys.enable_tenant_rls('pay.split_payment_cash');
CALL sys.attach_touch_trigger('pay.split_payment_cash');
CALL audit.attach_row_audit('pay.split_payment_cash');
GRANT SELECT, INSERT, UPDATE ON pay.split_payment_cash TO yhrm_app_pay;
