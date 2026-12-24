-- pay: PIT of retro pay recalculated in the origin month (BR-PAY-064, Payroll phase 2, Dev3).
--
--   * pay.pit_retro_setting  how a legal entity taxes retro pay from a payment month on: PAYMENT_MONTH (the default
--                            and Phase 1 behaviour, also when no row exists) or ORIGIN_MONTH (recalculated in the
--                            origin month, the difference withheld / refunded by the paying run and declared on a
--                            supplementary 05/KK-TNCN) [verify-legal]. The row in force for a payment month is the one
--                            with the latest effective_from not after it.
--   * pay.pit_retro_recalc   one row per paying run x retro case under ORIGIN_MONTH: the origin month's frozen PIT
--                            base, the retro taxable delta, the tax before / after and the difference. Rewritten while
--                            the run is recalculated (deleted and inserted again); the supplementary-return report and
--                            the year-end finalisation read the rows of frozen runs only.
-- Expand only: two new tables.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE pay.pit_retro_setting (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  legal_entity_id  uuid NOT NULL,                           -- soft core.legal_entity
  mode             text NOT NULL,                           -- PAYMENT_MONTH | ORIGIN_MONTH
  effective_from   sys.month_date NOT NULL,                 -- first payment month it applies to
  note             text,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  CONSTRAINT pit_retro_setting_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT pit_retro_setting_uq UNIQUE (tenant_id, legal_entity_id, effective_from),
  CONSTRAINT pit_retro_setting_mode_ck CHECK (mode IN ('PAYMENT_MONTH','ORIGIN_MONTH'))
);
COMMENT ON TABLE pay.pit_retro_setting IS
  'How a legal entity taxes retro pay from a payment month on (BR-PAY-064); default PAYMENT_MONTH; append-only';
COMMENT ON COLUMN pay.pit_retro_setting.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.pit_retro_setting.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.pit_retro_setting.legal_entity_id IS 'pii:P0 legal entity (soft reference)';
COMMENT ON COLUMN pay.pit_retro_setting.mode IS 'pii:P0 PAYMENT_MONTH | ORIGIN_MONTH';
COMMENT ON COLUMN pay.pit_retro_setting.effective_from IS 'pii:P0 first payment month';
COMMENT ON COLUMN pay.pit_retro_setting.note IS 'pii:P1 free text';
COMMENT ON COLUMN pay.pit_retro_setting.created_at IS 'pii:P0';
COMMENT ON COLUMN pay.pit_retro_setting.created_by IS 'pii:P1 user account';

CREATE TABLE pay.pit_retro_recalc (
  tenant_id              uuid NOT NULL,
  id                     uuid NOT NULL DEFAULT sys.uuid_v7(),
  run_id                 uuid NOT NULL,                     -- paying run
  retro_case_id          uuid NOT NULL,                     -- pay.retro_case paid (same schema, soft)
  employment_id          uuid NOT NULL,                     -- soft hr
  person_id              uuid NOT NULL,                     -- soft hr
  legal_entity_id        uuid NOT NULL,                     -- soft core
  origin_month           sys.month_date NOT NULL,
  payment_month          sys.month_date NOT NULL,
  residency              text NOT NULL,                     -- RESIDENT | NON_RESIDENT (of the origin month)
  base_taxable_amount    sys.money_amount NOT NULL DEFAULT 0, -- origin month's frozen PIT base (+ earlier deltas)
  taxable_delta_amount   sys.money_amount NOT NULL DEFAULT 0, -- retro taxable income of the origin month
  original_tax_amount    sys.money_amount NOT NULL DEFAULT 0,
  recalculated_tax_amount sys.money_amount NOT NULL DEFAULT 0,
  tax_delta_amount       sys.money_amount NOT NULL DEFAULT 0, -- withheld (+) / refunded (-) by the paying run
  created_at             timestamptz NOT NULL DEFAULT now(),
  created_by             uuid,
  CONSTRAINT pit_retro_recalc_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT pit_retro_recalc_run_fk FOREIGN KEY (tenant_id, run_id) REFERENCES pay.payroll_run (tenant_id, id)
    ON DELETE CASCADE,
  CONSTRAINT pit_retro_recalc_uq UNIQUE (tenant_id, run_id, retro_case_id),
  CONSTRAINT pit_retro_recalc_residency_ck CHECK (residency IN ('RESIDENT','NON_RESIDENT')),
  CONSTRAINT pit_retro_recalc_month_ck CHECK (payment_month > origin_month)
);
CREATE INDEX pit_retro_recalc_emp_ix ON pay.pit_retro_recalc (tenant_id, employment_id, origin_month);
CREATE INDEX pit_retro_recalc_le_ix ON pay.pit_retro_recalc (tenant_id, legal_entity_id, origin_month);
COMMENT ON TABLE pay.pit_retro_recalc IS
  'Origin-month PIT recalculation of retro pay under ORIGIN_MONTH (BR-PAY-064), per paying run and retro case';
COMMENT ON COLUMN pay.pit_retro_recalc.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.pit_retro_recalc.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.pit_retro_recalc.run_id IS 'pii:P0 paying run';
COMMENT ON COLUMN pay.pit_retro_recalc.retro_case_id IS 'pii:P0 retro case';
COMMENT ON COLUMN pay.pit_retro_recalc.employment_id IS 'pii:P1 employment (soft reference)';
COMMENT ON COLUMN pay.pit_retro_recalc.person_id IS 'pii:P1 person (soft reference)';
COMMENT ON COLUMN pay.pit_retro_recalc.legal_entity_id IS 'pii:P0 legal entity (soft reference)';
COMMENT ON COLUMN pay.pit_retro_recalc.origin_month IS 'pii:P0 origin month';
COMMENT ON COLUMN pay.pit_retro_recalc.payment_month IS 'pii:P0 payment month';
COMMENT ON COLUMN pay.pit_retro_recalc.residency IS 'pii:P1 tax residency of the origin month';
COMMENT ON COLUMN pay.pit_retro_recalc.base_taxable_amount IS 'pii:P2 origin month PIT base';
COMMENT ON COLUMN pay.pit_retro_recalc.taxable_delta_amount IS 'pii:P2 retro taxable income';
COMMENT ON COLUMN pay.pit_retro_recalc.original_tax_amount IS 'pii:P2 tax before';
COMMENT ON COLUMN pay.pit_retro_recalc.recalculated_tax_amount IS 'pii:P2 tax after';
COMMENT ON COLUMN pay.pit_retro_recalc.tax_delta_amount IS 'pii:P2 difference withheld / refunded';
COMMENT ON COLUMN pay.pit_retro_recalc.created_at IS 'pii:P0';
COMMENT ON COLUMN pay.pit_retro_recalc.created_by IS 'pii:P1 user account';

CALL sys.enable_tenant_rls('pay.pit_retro_setting'::regclass);
CALL sys.enable_tenant_rls('pay.pit_retro_recalc'::regclass);
CALL audit.attach_row_audit('pay.pit_retro_setting'::regclass);
GRANT SELECT, INSERT ON pay.pit_retro_setting TO yhrm_app_pay;
GRANT SELECT, INSERT, DELETE ON pay.pit_retro_recalc TO yhrm_app_pay;
