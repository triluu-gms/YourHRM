-- pay: income of a previous employer of the same group in the tax year, for the PIT finalisation (BR-PAY-063,
-- Payroll phase 2, Dev3).
--
--   * pay.prior_employer_income  what an employee transferred within the group earned at the previous employer in the
--                                tax year: taxable income, compulsory insurance, other deductions and PIT withheld.
--                                GROUP_ENTITY: another legal entity of the tenant, figures summed from its frozen
--                                payroll and opening balances when recorded (a frozen copy: later changes there need a
--                                new record); EXTERNAL: a group company outside YourHRM, entered from its withholding
--                                certificate. The finalising legal entity adds ACTIVE rows to the employee's annual PIT
--                                (05-1) instead of reading the other legal entity's runs.
-- Expand only: one new table.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE pay.prior_employer_income (
  tenant_id               uuid NOT NULL,
  id                      uuid NOT NULL DEFAULT sys.uuid_v7(),
  legal_entity_id         uuid NOT NULL,                     -- finalising legal entity (soft core)
  employment_id           uuid NOT NULL,                     -- employment at the finalising legal entity (soft hr)
  person_id               uuid NOT NULL,                     -- soft hr
  tax_year                smallint NOT NULL,
  source_kind             text NOT NULL,                     -- GROUP_ENTITY | EXTERNAL
  source_legal_entity_id  uuid,                              -- GROUP_ENTITY: the previous legal entity (soft core)
  source_employer_name    text,                              -- EXTERNAL: name of the previous employer
  source_employer_mst     text,                              -- EXTERNAL: its (organisation) tax code
  from_month              sys.month_date NOT NULL,
  to_month                sys.month_date NOT NULL,
  taxable_income_amount   sys.money_amount NOT NULL DEFAULT 0,
  insurance_amount        sys.money_amount NOT NULL DEFAULT 0,
  other_deduction_amount  sys.money_amount NOT NULL DEFAULT 0,
  pit_withheld_amount     sys.money_amount NOT NULL DEFAULT 0,
  certificate_ref         text,                              -- withholding certificate of the previous employer
  status                  text NOT NULL DEFAULT 'ACTIVE',    -- ACTIVE | CANCELLED
  cancel_reason           text,
  note                    text,
  created_at              timestamptz NOT NULL DEFAULT now(),
  created_by              uuid,
  updated_at              timestamptz NOT NULL DEFAULT now(),
  updated_by              uuid,
  version                 int NOT NULL DEFAULT 0,
  CONSTRAINT prior_employer_income_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT prior_employer_income_kind_ck CHECK (
       (source_kind = 'GROUP_ENTITY' AND source_legal_entity_id IS NOT NULL
        AND source_legal_entity_id <> legal_entity_id)
    OR (source_kind = 'EXTERNAL' AND source_legal_entity_id IS NULL AND source_employer_name IS NOT NULL)),
  CONSTRAINT prior_employer_income_months_ck CHECK (to_month >= from_month
    AND extract(year FROM from_month) = tax_year AND extract(year FROM to_month) = tax_year),
  CONSTRAINT prior_employer_income_amounts_ck CHECK (taxable_income_amount >= 0 AND insurance_amount >= 0
    AND other_deduction_amount >= 0 AND pit_withheld_amount >= 0),
  CONSTRAINT prior_employer_income_status_ck CHECK (status IN ('ACTIVE','CANCELLED')),
  CONSTRAINT prior_employer_income_cancel_ck CHECK (status <> 'CANCELLED' OR cancel_reason IS NOT NULL)
);
-- one active record per employment, year and previous legal entity of the group
CREATE UNIQUE INDEX prior_employer_income_group_uq
  ON pay.prior_employer_income (tenant_id, employment_id, tax_year, source_legal_entity_id)
  WHERE status = 'ACTIVE' AND source_kind = 'GROUP_ENTITY';
CREATE INDEX prior_employer_income_le_ix ON pay.prior_employer_income (tenant_id, legal_entity_id, tax_year);
CREATE INDEX prior_employer_income_emp_ix ON pay.prior_employer_income (tenant_id, employment_id, tax_year);

COMMENT ON TABLE pay.prior_employer_income IS
  'Income of a previous employer of the group in the tax year for the PIT finalisation (BR-PAY-063)';
COMMENT ON COLUMN pay.prior_employer_income.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.prior_employer_income.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.prior_employer_income.legal_entity_id IS 'pii:P0 finalising legal entity (soft reference)';
COMMENT ON COLUMN pay.prior_employer_income.employment_id IS 'pii:P1 employment (soft reference)';
COMMENT ON COLUMN pay.prior_employer_income.person_id IS 'pii:P1 person (soft reference)';
COMMENT ON COLUMN pay.prior_employer_income.tax_year IS 'pii:P0 tax year';
COMMENT ON COLUMN pay.prior_employer_income.source_kind IS 'pii:P0 GROUP_ENTITY | EXTERNAL';
COMMENT ON COLUMN pay.prior_employer_income.source_legal_entity_id IS 'pii:P0 previous legal entity (soft reference)';
COMMENT ON COLUMN pay.prior_employer_income.source_employer_name IS 'pii:P0 previous employer (organisation)';
COMMENT ON COLUMN pay.prior_employer_income.source_employer_mst IS 'pii:P0 previous employer tax code (organisation)';
COMMENT ON COLUMN pay.prior_employer_income.from_month IS 'pii:P0 first month';
COMMENT ON COLUMN pay.prior_employer_income.to_month IS 'pii:P0 last month';
COMMENT ON COLUMN pay.prior_employer_income.taxable_income_amount IS 'pii:P2 taxable income';
COMMENT ON COLUMN pay.prior_employer_income.insurance_amount IS 'pii:P2 compulsory insurance deducted';
COMMENT ON COLUMN pay.prior_employer_income.other_deduction_amount IS 'pii:P2 other deductions';
COMMENT ON COLUMN pay.prior_employer_income.pit_withheld_amount IS 'pii:P2 PIT withheld';
COMMENT ON COLUMN pay.prior_employer_income.certificate_ref IS 'pii:P1 withholding certificate reference';
COMMENT ON COLUMN pay.prior_employer_income.status IS 'pii:P0 ACTIVE | CANCELLED';
COMMENT ON COLUMN pay.prior_employer_income.cancel_reason IS 'pii:P1 free text';
COMMENT ON COLUMN pay.prior_employer_income.note IS 'pii:P1 free text';
COMMENT ON COLUMN pay.prior_employer_income.created_at IS 'pii:P0';
COMMENT ON COLUMN pay.prior_employer_income.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.prior_employer_income.updated_at IS 'pii:P0';
COMMENT ON COLUMN pay.prior_employer_income.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.prior_employer_income.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('pay.prior_employer_income'::regclass);
CALL sys.attach_touch_trigger('pay.prior_employer_income'::regclass);
CALL audit.attach_row_audit('pay.prior_employer_income'::regclass);
GRANT SELECT, INSERT, UPDATE ON pay.prior_employer_income TO yhrm_app_pay;
