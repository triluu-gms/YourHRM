-- pay: foreign-currency salaries converted to VND (BR-PAY-013, IF-PAY-C-33, Payroll phase 2, Dev1).
--
--   * pay.fx_policy      which Core exchange rate converts a foreign-currency salary (rate type) and on which date
--                        (PAY_DATE / PERIOD_END / PERIOD_START of the pay period), per legal entity or tenant-wide
--                        (legal_entity_id NULL), effective-dated [valid_from, valid_to). Without a policy the BRD
--                        example applies: BANK_BUY on the pay date.
--   * pay.fx_conversion  the rate a payroll run used per employment and salary-record version (the rate is kept with
--                        the result): currency, rate type, rate date, rate, source. Written with the input snapshot;
--                        replaced on every recalculation (calc_seq), removed with the run. SI and PIT are always
--                        computed on the VND amounts. No amounts of employees: rates only.
-- Expand only: two new tables. VND salaries never get a row, so nothing changes for existing tenants.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE pay.fx_policy (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  legal_entity_id  uuid,                                         -- -> core.legal_entity (soft); NULL = tenant-wide
  scope_key        uuid GENERATED ALWAYS AS
                     (coalesce(legal_entity_id, '00000000-0000-0000-0000-000000000000'::uuid)) STORED,
  rate_type        text NOT NULL,
  rate_date_rule   text NOT NULL,
  valid_from       date NOT NULL,
  valid_to         date,                                         -- exclusive
  valid_during     daterange GENERATED ALWAYS AS (daterange(valid_from, valid_to, '[)')) STORED,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  version          int NOT NULL DEFAULT 0,
  CONSTRAINT fx_policy_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT fx_policy_rate_type_ck CHECK (rate_type IN ('SBV_CENTRAL','BANK_BUY','BANK_SELL','BANK_TRANSFER')),
  CONSTRAINT fx_policy_date_rule_ck CHECK (rate_date_rule IN ('PAY_DATE','PERIOD_END','PERIOD_START')),
  CONSTRAINT fx_policy_period_ck CHECK (valid_to IS NULL OR valid_to > valid_from),
  CONSTRAINT fx_policy_ex EXCLUDE USING gist (tenant_id WITH =, scope_key WITH =, valid_during WITH &&)
);
COMMENT ON TABLE pay.fx_policy IS
  'Exchange rate type and date converting foreign-currency salaries to VND (BR-PAY-013), per legal entity / tenant';
COMMENT ON COLUMN pay.fx_policy.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.fx_policy.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.fx_policy.legal_entity_id IS 'pii:P0 legal entity (soft reference), NULL = tenant-wide';
COMMENT ON COLUMN pay.fx_policy.scope_key IS 'pii:P0 generated: legal entity or the nil uuid (tenant-wide)';
COMMENT ON COLUMN pay.fx_policy.rate_type IS 'pii:P0 Core rate type: SBV_CENTRAL | BANK_BUY | BANK_SELL | BANK_TRANSFER';
COMMENT ON COLUMN pay.fx_policy.rate_date_rule IS 'pii:P0 PAY_DATE | PERIOD_END | PERIOD_START of the pay period';
COMMENT ON COLUMN pay.fx_policy.valid_from IS 'pii:P0 first day';
COMMENT ON COLUMN pay.fx_policy.valid_to IS 'pii:P0 first day no longer valid (exclusive), null open';
COMMENT ON COLUMN pay.fx_policy.valid_during IS 'pii:P0 generated range';
COMMENT ON COLUMN pay.fx_policy.created_at IS 'pii:P0';
COMMENT ON COLUMN pay.fx_policy.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.fx_policy.updated_at IS 'pii:P0';
COMMENT ON COLUMN pay.fx_policy.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.fx_policy.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('pay.fx_policy'::regclass);
CALL audit.attach_row_audit('pay.fx_policy'::regclass);
GRANT SELECT, INSERT, UPDATE, DELETE ON pay.fx_policy TO yhrm_app_pay;

CREATE TABLE pay.fx_conversion (
  tenant_id         uuid NOT NULL,
  id                uuid NOT NULL DEFAULT sys.uuid_v7(),
  run_id            uuid NOT NULL,
  employment_id     uuid NOT NULL,                              -- soft hr
  calc_seq          int NOT NULL,
  salary_record_id  uuid NOT NULL,                              -- soft hr.salary_record (version)
  from_currency     sys.currency_code NOT NULL,
  to_currency       sys.currency_code NOT NULL DEFAULT 'VND',
  rate_type         text NOT NULL,
  rate_date_rule    text NOT NULL,
  asked_date        date NOT NULL,                              -- the date the rule gave
  rate_date         date NOT NULL,                              -- the date of the rate Core returned (on or before)
  rate              numeric(19,8) NOT NULL,
  source            text NOT NULL,
  tenant_override   boolean NOT NULL DEFAULT false,
  created_at        timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT fx_conversion_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT fx_conversion_run_fk FOREIGN KEY (tenant_id, run_id)
    REFERENCES pay.payroll_run (tenant_id, id) ON DELETE CASCADE,
  CONSTRAINT fx_conversion_uq UNIQUE (tenant_id, run_id, employment_id, salary_record_id),
  CONSTRAINT fx_conversion_rate_ck CHECK (rate > 0),
  CONSTRAINT fx_conversion_ccy_ck CHECK (from_currency <> to_currency)
);
CREATE INDEX fx_conversion_run_ix ON pay.fx_conversion (tenant_id, run_id);
COMMENT ON TABLE pay.fx_conversion IS
  'Exchange rate a payroll run used per employment and foreign-currency salary version (BR-PAY-013); rates only';
COMMENT ON COLUMN pay.fx_conversion.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.fx_conversion.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.fx_conversion.run_id IS 'pii:P0 payroll run';
COMMENT ON COLUMN pay.fx_conversion.employment_id IS 'pii:P1 employment (soft reference)';
COMMENT ON COLUMN pay.fx_conversion.calc_seq IS 'pii:P0 calculation sequence of the run that wrote it';
COMMENT ON COLUMN pay.fx_conversion.salary_record_id IS 'pii:P1 salary-record version (soft reference)';
COMMENT ON COLUMN pay.fx_conversion.from_currency IS 'pii:P1 currency of the salary';
COMMENT ON COLUMN pay.fx_conversion.to_currency IS 'pii:P0 VND';
COMMENT ON COLUMN pay.fx_conversion.rate_type IS 'pii:P0 Core rate type used';
COMMENT ON COLUMN pay.fx_conversion.rate_date_rule IS 'pii:P0 PAY_DATE | PERIOD_END | PERIOD_START';
COMMENT ON COLUMN pay.fx_conversion.asked_date IS 'pii:P0 date given by the rule';
COMMENT ON COLUMN pay.fx_conversion.rate_date IS 'pii:P0 date of the rate used';
COMMENT ON COLUMN pay.fx_conversion.rate IS 'pii:P0 VND per one unit of the salary currency';
COMMENT ON COLUMN pay.fx_conversion.source IS 'pii:P0 source of the rate (SBV, bank, tenant)';
COMMENT ON COLUMN pay.fx_conversion.tenant_override IS 'pii:P0 the tenant''s own rate shadowed the reference';
COMMENT ON COLUMN pay.fx_conversion.created_at IS 'pii:P0';

CALL sys.enable_tenant_rls('pay.fx_conversion'::regclass);
GRANT SELECT, INSERT, DELETE ON pay.fx_conversion TO yhrm_app_pay;
