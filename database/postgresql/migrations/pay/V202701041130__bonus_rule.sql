-- pay: eligibility and proration rules of the 13th-month salary and the Tết bonus (BR-PAY-070 / BR-PAY-077 phase-2
-- part, R2-14; Payroll phase 2, Dev2).
--
--   * pay.bonus_rule         a policy of the tenant (optionally of one legal entity): which pay component it pays,
--                            the basis (a fixed amount, months of the base salary at the reference date, or months of
--                            the average base salary of the year), who is eligible (minimum service at the reference
--                            date, excluded worker categories / contract types, leavers excluded or prorated) and how
--                            the amount is prorated (none, months worked with a minimum of days, or days worked).
--                            settlement_prorata: a leaver's final settlement pays the prorated 13th month of the year.
--                            Effective-dated (Pattern A, one rule code = one row; a new policy = a new code).
--   * pay.bonus_eligibility  the computed list of one rule x bonus year: per employment eligible or not with the
--                            reason, service and worked months, proration factor, basis and amount; APPLIED once its
--                            amounts were entered as BONUS variable inputs of a pay period (the BONUS run pays them).
--                            A recomputation supersedes the COMPUTED rows; APPLIED rows stay.
-- Expand only: two new tables.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE pay.bonus_rule (
  tenant_id                   uuid NOT NULL,
  id                          uuid NOT NULL DEFAULT sys.uuid_v7(),
  code                        text NOT NULL,
  name_vi                     text NOT NULL,
  name_en                     text,
  bonus_kind                  text NOT NULL,                -- THIRTEENTH_MONTH | TET_BONUS
  legal_entity_id             uuid,                         -- soft core; NULL = every legal entity
  component_code              text NOT NULL,                -- the pay component paid (soft, catalogue code)
  basis_kind                  text NOT NULL,                -- FIXED_AMOUNT | BASE_SALARY | AVERAGE_BASE_SALARY
  fixed_amount                sys.money_amount,
  multiplier                  numeric(9,4) NOT NULL DEFAULT 1,
  min_service_months          int NOT NULL DEFAULT 0,
  excluded_worker_categories  text[] NOT NULL DEFAULT '{}',
  excluded_contract_types     text[] NOT NULL DEFAULT '{}',
  leaver_policy               text NOT NULL DEFAULT 'EXCLUDED',  -- EXCLUDED | PRORATED
  proration_method            text NOT NULL DEFAULT 'NONE',      -- NONE | MONTHS_WORKED | DAYS_WORKED
  month_min_days              int NOT NULL DEFAULT 15,      -- MONTHS_WORKED: a month counts from this many days
  rounding_unit               int NOT NULL DEFAULT 1000,    -- the amount is rounded half-up to this unit (VND)
  settlement_prorata          boolean NOT NULL DEFAULT false,
  status                      text NOT NULL DEFAULT 'ACTIVE',    -- ACTIVE | INACTIVE
  valid_from                  date NOT NULL,
  valid_to                    date,
  note                        text,
  created_at                  timestamptz NOT NULL DEFAULT now(),
  created_by                  uuid,
  updated_at                  timestamptz NOT NULL DEFAULT now(),
  updated_by                  uuid,
  version                     int NOT NULL DEFAULT 0,
  CONSTRAINT bonus_rule_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT bonus_rule_code_uq UNIQUE (tenant_id, code),
  CONSTRAINT bonus_rule_code_ck CHECK (code ~ '^[A-Z][A-Z0-9_]{1,39}$'),
  CONSTRAINT bonus_rule_kind_ck CHECK (bonus_kind IN ('THIRTEENTH_MONTH','TET_BONUS')),
  CONSTRAINT bonus_rule_basis_ck CHECK (basis_kind IN ('FIXED_AMOUNT','BASE_SALARY','AVERAGE_BASE_SALARY')
    AND (basis_kind <> 'FIXED_AMOUNT' OR fixed_amount IS NOT NULL)),
  CONSTRAINT bonus_rule_amounts_ck CHECK ((fixed_amount IS NULL OR fixed_amount >= 0) AND multiplier >= 0),
  CONSTRAINT bonus_rule_service_ck CHECK (min_service_months >= 0),
  CONSTRAINT bonus_rule_leaver_ck CHECK (leaver_policy IN ('EXCLUDED','PRORATED')),
  CONSTRAINT bonus_rule_proration_ck CHECK (proration_method IN ('NONE','MONTHS_WORKED','DAYS_WORKED')),
  CONSTRAINT bonus_rule_min_days_ck CHECK (month_min_days BETWEEN 0 AND 31),
  CONSTRAINT bonus_rule_rounding_ck CHECK (rounding_unit >= 1),
  CONSTRAINT bonus_rule_status_ck CHECK (status IN ('ACTIVE','INACTIVE')),
  CONSTRAINT bonus_rule_period_ck CHECK (valid_to IS NULL OR valid_to > valid_from)
);
CREATE INDEX bonus_rule_kind_ix ON pay.bonus_rule (tenant_id, bonus_kind, status);
COMMENT ON TABLE pay.bonus_rule IS
  'BR-PAY-070/077 (R2-14): eligibility and proration policy of the 13th month / Tết bonus; valid_to exclusive';
COMMENT ON COLUMN pay.bonus_rule.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.bonus_rule.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.bonus_rule.code IS 'pii:P0 rule code';
COMMENT ON COLUMN pay.bonus_rule.name_vi IS 'pii:P0';
COMMENT ON COLUMN pay.bonus_rule.name_en IS 'pii:P0';
COMMENT ON COLUMN pay.bonus_rule.bonus_kind IS 'pii:P0 THIRTEENTH_MONTH | TET_BONUS';
COMMENT ON COLUMN pay.bonus_rule.legal_entity_id IS 'pii:P0 legal entity (soft reference); NULL = all';
COMMENT ON COLUMN pay.bonus_rule.component_code IS 'pii:P0 pay component code';
COMMENT ON COLUMN pay.bonus_rule.basis_kind IS 'pii:P0 FIXED_AMOUNT | BASE_SALARY | AVERAGE_BASE_SALARY';
COMMENT ON COLUMN pay.bonus_rule.fixed_amount IS 'pii:P0 policy amount (not personal)';
COMMENT ON COLUMN pay.bonus_rule.multiplier IS 'pii:P0 months of the basis';
COMMENT ON COLUMN pay.bonus_rule.min_service_months IS 'pii:P0';
COMMENT ON COLUMN pay.bonus_rule.excluded_worker_categories IS 'pii:P0 worker category codes';
COMMENT ON COLUMN pay.bonus_rule.excluded_contract_types IS 'pii:P0 contract type codes';
COMMENT ON COLUMN pay.bonus_rule.leaver_policy IS 'pii:P0 EXCLUDED | PRORATED';
COMMENT ON COLUMN pay.bonus_rule.proration_method IS 'pii:P0 NONE | MONTHS_WORKED | DAYS_WORKED';
COMMENT ON COLUMN pay.bonus_rule.month_min_days IS 'pii:P0';
COMMENT ON COLUMN pay.bonus_rule.rounding_unit IS 'pii:P0 VND';
COMMENT ON COLUMN pay.bonus_rule.settlement_prorata IS 'pii:P0 the final settlement pays the prorated 13th month';
COMMENT ON COLUMN pay.bonus_rule.status IS 'pii:P0 ACTIVE | INACTIVE';
COMMENT ON COLUMN pay.bonus_rule.valid_from IS 'pii:P0';
COMMENT ON COLUMN pay.bonus_rule.valid_to IS 'pii:P0 exclusive';
COMMENT ON COLUMN pay.bonus_rule.note IS 'pii:P1 free text';
COMMENT ON COLUMN pay.bonus_rule.created_at IS 'pii:P0';
COMMENT ON COLUMN pay.bonus_rule.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.bonus_rule.updated_at IS 'pii:P0';
COMMENT ON COLUMN pay.bonus_rule.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.bonus_rule.version IS 'pii:P0 optimistic lock';

CREATE TABLE pay.bonus_eligibility (
  tenant_id           uuid NOT NULL,
  id                  uuid NOT NULL DEFAULT sys.uuid_v7(),
  rule_id             uuid NOT NULL,
  bonus_year          smallint NOT NULL,
  reference_date      date NOT NULL,
  employment_id       uuid NOT NULL,                        -- soft hr
  legal_entity_id     uuid NOT NULL,                        -- soft core (data scope)
  employee_no         text,
  eligible            boolean NOT NULL,
  reason_code         text NOT NULL,                        -- ELIGIBLE | PRORATED | SERVICE_TOO_SHORT | LEAVER | ...
  service_months      int NOT NULL DEFAULT 0,
  worked_units        numeric(7,2) NOT NULL DEFAULT 0,      -- months or days worked in the year
  proration_factor    numeric(9,6) NOT NULL DEFAULT 0,
  basis_amount        sys.money_amount NOT NULL DEFAULT 0,
  amount              sys.money_amount NOT NULL DEFAULT 0,
  status              text NOT NULL DEFAULT 'COMPUTED',     -- COMPUTED | APPLIED | SUPERSEDED
  pay_period_id       uuid,                                 -- APPLIED: the period whose BONUS inputs carry it
  input_batch_id      uuid,                                 -- APPLIED: the variable-input batch
  computed_at         timestamptz NOT NULL DEFAULT now(),
  computed_by         uuid,
  updated_at          timestamptz NOT NULL DEFAULT now(),
  updated_by          uuid,
  version             int NOT NULL DEFAULT 0,
  CONSTRAINT bonus_eligibility_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT bonus_eligibility_rule_fk FOREIGN KEY (tenant_id, rule_id) REFERENCES pay.bonus_rule (tenant_id, id),
  CONSTRAINT bonus_eligibility_status_ck CHECK (status IN ('COMPUTED','APPLIED','SUPERSEDED')),
  CONSTRAINT bonus_eligibility_applied_ck CHECK (status <> 'APPLIED' OR (pay_period_id IS NOT NULL AND eligible)),
  CONSTRAINT bonus_eligibility_amount_ck CHECK (amount >= 0 AND basis_amount >= 0 AND (eligible OR amount = 0)),
  CONSTRAINT bonus_eligibility_factor_ck CHECK (proration_factor BETWEEN 0 AND 1)
);
CREATE UNIQUE INDEX bonus_eligibility_current_uq ON pay.bonus_eligibility (tenant_id, rule_id, bonus_year, employment_id)
  WHERE status <> 'SUPERSEDED';
CREATE INDEX bonus_eligibility_employment_ix ON pay.bonus_eligibility (tenant_id, employment_id, bonus_year);
COMMENT ON TABLE pay.bonus_eligibility IS
  'BR-PAY-070/077 (R2-14): computed eligibility and prorated amount per rule x year x employment';
COMMENT ON COLUMN pay.bonus_eligibility.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.bonus_eligibility.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.bonus_eligibility.rule_id IS 'pii:P0 bonus rule';
COMMENT ON COLUMN pay.bonus_eligibility.bonus_year IS 'pii:P0';
COMMENT ON COLUMN pay.bonus_eligibility.reference_date IS 'pii:P0';
COMMENT ON COLUMN pay.bonus_eligibility.employment_id IS 'pii:P1 employment (soft reference)';
COMMENT ON COLUMN pay.bonus_eligibility.legal_entity_id IS 'pii:P0 legal entity (soft reference)';
COMMENT ON COLUMN pay.bonus_eligibility.employee_no IS 'pii:P1';
COMMENT ON COLUMN pay.bonus_eligibility.eligible IS 'pii:P1';
COMMENT ON COLUMN pay.bonus_eligibility.reason_code IS 'pii:P1';
COMMENT ON COLUMN pay.bonus_eligibility.service_months IS 'pii:P1';
COMMENT ON COLUMN pay.bonus_eligibility.worked_units IS 'pii:P1';
COMMENT ON COLUMN pay.bonus_eligibility.proration_factor IS 'pii:P1';
COMMENT ON COLUMN pay.bonus_eligibility.basis_amount IS 'pii:P2 not encrypted (X-01)';
COMMENT ON COLUMN pay.bonus_eligibility.amount IS 'pii:P2 not encrypted (X-01)';
COMMENT ON COLUMN pay.bonus_eligibility.status IS 'pii:P0 COMPUTED | APPLIED | SUPERSEDED';
COMMENT ON COLUMN pay.bonus_eligibility.pay_period_id IS 'pii:P0 pay period';
COMMENT ON COLUMN pay.bonus_eligibility.input_batch_id IS 'pii:P0 variable-input batch';
COMMENT ON COLUMN pay.bonus_eligibility.computed_at IS 'pii:P0';
COMMENT ON COLUMN pay.bonus_eligibility.computed_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.bonus_eligibility.updated_at IS 'pii:P0';
COMMENT ON COLUMN pay.bonus_eligibility.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.bonus_eligibility.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('pay.bonus_rule'::regclass);
CALL sys.attach_touch_trigger('pay.bonus_rule'::regclass);
CALL audit.attach_row_audit('pay.bonus_rule'::regclass);
GRANT SELECT, INSERT, UPDATE ON pay.bonus_rule TO yhrm_app_pay;

CALL sys.enable_tenant_rls('pay.bonus_eligibility'::regclass);
CALL sys.attach_touch_trigger('pay.bonus_eligibility'::regclass);
GRANT SELECT, INSERT, UPDATE ON pay.bonus_eligibility TO yhrm_app_pay;
