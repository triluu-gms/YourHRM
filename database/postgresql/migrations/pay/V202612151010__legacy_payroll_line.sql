-- pay: the customer's legacy final payroll for the optional pre-go-live comparison (BR-SAAS-073, US-SAAS-069/070,
-- R2-03). Loaded through Core's import engine as PAY_LEGACY_PAYROLL (one row per employee x legacy pay item of one
-- month); each legacy item is mapped to a Payroll element code through the setting pay.comparison_element_map. A
-- COMPARISON run of the same month (never approvable) is compared with these lines in SaaS's variance report.
-- Re-importing the same employee x item x month replaces the amount (idempotent upsert on the business key).
SET lock_timeout = '3s';

CREATE TABLE pay.legacy_payroll_line (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  legal_entity_id  uuid NOT NULL,                             -- soft core
  period_month     sys.month_date NOT NULL,
  employment_id    uuid NOT NULL,                             -- soft hr (from the employee projection)
  employee_no      text NOT NULL,
  legacy_code      text NOT NULL,                             -- the customer's pay item / column code
  legacy_name      text,
  element_code     text,                                      -- mapped Payroll element; NULL = not mapped
  amount           sys.money_amount NOT NULL,
  import_job_id    uuid NOT NULL,                             -- soft core.import_job
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  CONSTRAINT legacy_payroll_line_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT legacy_payroll_line_uq UNIQUE (tenant_id, legal_entity_id, period_month, employee_no, legacy_code),
  CONSTRAINT legacy_payroll_line_code_ck CHECK (btrim(legacy_code) <> '')
);
CREATE INDEX legacy_payroll_line_job_ix ON pay.legacy_payroll_line (tenant_id, import_job_id);
COMMENT ON TABLE pay.legacy_payroll_line IS
  'Legacy final payroll of the customer for the one-month comparison (BR-SAAS-073); evidence only, never paid.';
COMMENT ON COLUMN pay.legacy_payroll_line.legal_entity_id IS 'pii:P1';
COMMENT ON COLUMN pay.legacy_payroll_line.period_month IS 'pii:P1';
COMMENT ON COLUMN pay.legacy_payroll_line.employment_id IS 'pii:P1';
COMMENT ON COLUMN pay.legacy_payroll_line.employee_no IS 'pii:P1';
COMMENT ON COLUMN pay.legacy_payroll_line.legacy_code IS 'pii:P1';
COMMENT ON COLUMN pay.legacy_payroll_line.legacy_name IS 'pii:P1';
COMMENT ON COLUMN pay.legacy_payroll_line.element_code IS 'pii:P1';
COMMENT ON COLUMN pay.legacy_payroll_line.amount IS 'pii:P2 not encrypted (X-01)';
COMMENT ON COLUMN pay.legacy_payroll_line.import_job_id IS 'pii:P1';

CALL sys.enable_tenant_rls('pay.legacy_payroll_line');
CALL sys.attach_touch_trigger('pay.legacy_payroll_line');
GRANT SELECT, INSERT, UPDATE, DELETE ON pay.legacy_payroll_line TO yhrm_app_pay;
