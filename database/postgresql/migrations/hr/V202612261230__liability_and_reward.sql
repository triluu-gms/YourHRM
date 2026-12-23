-- hr (Dev3 ppl-p2): material liability with instalments (BR-PPL-083, Labour Code art. 102 / 129 [verify-legal]) and
-- rewards to payroll (BR-PPL-085).
--   * hr.liability_case        damage caused by the employee, the compensation decided (never more than the damage),
--                              the monthly deduction plan; approval through Core workflow hr.MATERIAL_LIABILITY and a
--                              MATERIAL_LIABILITY decision. The monthly deduction is checked (warning) against the legal
--                              cap DEDUCTION.DAMAGE_COMPENSATION.CAP_PCT (30 % of the monthly pay) shared with Payroll,
--                              which enforces the cap on the real net (BR-PAY-092). Not a discipline sanction (art. 127).
--   * hr.liability_instalment  the plan, one row per pay month (display / reconciliation; Payroll deducts).
--   * hr.reward                the P2 shell of 003_hr.sql completed: title, reason, payroll component, approval.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE hr.liability_case (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  employment_id        uuid NOT NULL,
  legal_entity_id      uuid NOT NULL,
  discipline_case_id   uuid,
  offboarding_asset_id uuid,
  incident_date        date NOT NULL,
  description          text NOT NULL,
  damage_amount        sys.money_amount NOT NULL,
  compensation_amount  sys.money_amount NOT NULL,
  currency_code        sys.currency_code NOT NULL DEFAULT 'VND',
  monthly_amount       sys.money_amount NOT NULL,
  first_pay_month      sys.month_date NOT NULL,
  instalment_count     int NOT NULL,
  cap_pct              numeric(5,2),
  cap_warning          boolean NOT NULL DEFAULT false,
  decision_id          uuid,
  workflow_instance_id uuid,
  status               text NOT NULL DEFAULT 'DRAFT',
  cancel_reason        text,
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT liability_case_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT liability_case_employment_fk FOREIGN KEY (tenant_id, employment_id) REFERENCES hr.employment (tenant_id, id),
  CONSTRAINT liability_case_discipline_fk FOREIGN KEY (tenant_id, discipline_case_id) REFERENCES hr.discipline_case (tenant_id, id),
  CONSTRAINT liability_case_asset_fk FOREIGN KEY (tenant_id, offboarding_asset_id) REFERENCES hr.offboarding_asset (tenant_id, id),
  CONSTRAINT liability_case_decision_fk FOREIGN KEY (tenant_id, decision_id) REFERENCES hr.decision (tenant_id, id),
  CONSTRAINT liability_case_amounts_ck CHECK (damage_amount > 0 AND compensation_amount > 0
                                              AND compensation_amount <= damage_amount AND monthly_amount > 0
                                              AND monthly_amount <= compensation_amount),
  CONSTRAINT liability_case_count_ck CHECK (instalment_count BETWEEN 1 AND 600),
  CONSTRAINT liability_case_status_ck CHECK (status IN ('DRAFT','PENDING_APPROVAL','APPROVED','SETTLED','CANCELLED'))
);
CREATE INDEX liability_case_employment_ix ON hr.liability_case (tenant_id, employment_id);
COMMENT ON TABLE hr.liability_case IS 'Material liability (bồi thường thiệt hại) with a monthly deduction plan (BR-PPL-083).';
COMMENT ON COLUMN hr.liability_case.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.liability_case.id IS 'pii:P0';
COMMENT ON COLUMN hr.liability_case.employment_id IS 'pii:P1 employee';
COMMENT ON COLUMN hr.liability_case.legal_entity_id IS 'pii:P0';
COMMENT ON COLUMN hr.liability_case.discipline_case_id IS 'pii:P1 related discipline case, if any';
COMMENT ON COLUMN hr.liability_case.offboarding_asset_id IS 'pii:P1 lost / damaged asset at leaving, if any';
COMMENT ON COLUMN hr.liability_case.incident_date IS 'pii:P2';
COMMENT ON COLUMN hr.liability_case.description IS 'pii:P2 what was damaged and how';
COMMENT ON COLUMN hr.liability_case.damage_amount IS 'pii:P2 assessed damage';
COMMENT ON COLUMN hr.liability_case.compensation_amount IS 'pii:P2 amount the employee compensates (<= damage)';
COMMENT ON COLUMN hr.liability_case.currency_code IS 'pii:P0';
COMMENT ON COLUMN hr.liability_case.monthly_amount IS 'pii:P2 monthly deduction requested from Payroll';
COMMENT ON COLUMN hr.liability_case.first_pay_month IS 'pii:P0';
COMMENT ON COLUMN hr.liability_case.instalment_count IS 'pii:P0';
COMMENT ON COLUMN hr.liability_case.cap_pct IS 'pii:P0 legal cap percent when decided (DEDUCTION.DAMAGE_COMPENSATION.CAP_PCT)';
COMMENT ON COLUMN hr.liability_case.cap_warning IS 'pii:P2 monthly amount above the cap of the current salary (warning; Payroll caps)';
COMMENT ON COLUMN hr.liability_case.decision_id IS 'pii:P1 decision MATERIAL_LIABILITY';
COMMENT ON COLUMN hr.liability_case.workflow_instance_id IS 'pii:P0';
COMMENT ON COLUMN hr.liability_case.status IS 'pii:P0 DRAFT | PENDING_APPROVAL | APPROVED | SETTLED | CANCELLED';
COMMENT ON COLUMN hr.liability_case.cancel_reason IS 'pii:P2';
COMMENT ON COLUMN hr.liability_case.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.liability_case.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.liability_case.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.liability_case.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.liability_case.version IS 'pii:P0 optimistic lock';

CREATE TABLE hr.liability_instalment (
  tenant_id         uuid NOT NULL,
  id                uuid NOT NULL DEFAULT sys.uuid_v7(),
  liability_id      uuid NOT NULL,
  seq               int NOT NULL,
  pay_month         sys.month_date NOT NULL,
  amount            sys.money_amount NOT NULL,
  status            text NOT NULL DEFAULT 'PLANNED',
  created_at        timestamptz NOT NULL DEFAULT now(),
  created_by        uuid,
  updated_at        timestamptz NOT NULL DEFAULT now(),
  updated_by        uuid,
  version           int NOT NULL DEFAULT 0,
  CONSTRAINT liability_instalment_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT liability_instalment_case_fk FOREIGN KEY (tenant_id, liability_id) REFERENCES hr.liability_case (tenant_id, id),
  CONSTRAINT liability_instalment_amount_ck CHECK (amount > 0),
  CONSTRAINT liability_instalment_status_ck CHECK (status IN ('PLANNED','CANCELLED'))
);
CREATE UNIQUE INDEX liability_instalment_seq_uq ON hr.liability_instalment (tenant_id, liability_id, seq);
COMMENT ON TABLE hr.liability_instalment IS 'Monthly deduction plan of a material liability (BR-PPL-083); Payroll deducts and caps.';
COMMENT ON COLUMN hr.liability_instalment.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.liability_instalment.id IS 'pii:P0';
COMMENT ON COLUMN hr.liability_instalment.liability_id IS 'pii:P0';
COMMENT ON COLUMN hr.liability_instalment.seq IS 'pii:P0';
COMMENT ON COLUMN hr.liability_instalment.pay_month IS 'pii:P0';
COMMENT ON COLUMN hr.liability_instalment.amount IS 'pii:P2';
COMMENT ON COLUMN hr.liability_instalment.status IS 'pii:P0 PLANNED | CANCELLED';
COMMENT ON COLUMN hr.liability_instalment.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.liability_instalment.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.liability_instalment.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.liability_instalment.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.liability_instalment.version IS 'pii:P0 optimistic lock';

ALTER TABLE hr.reward
  ADD COLUMN legal_entity_id      uuid,
  ADD COLUMN title                text,
  ADD COLUMN reason               text,
  ADD COLUMN reward_date          date,
  ADD COLUMN component_code       text,
  ADD COLUMN workflow_instance_id uuid,
  ADD COLUMN approved_at          timestamptz,
  ADD COLUMN cancel_reason        text;
ALTER TABLE hr.reward ADD CONSTRAINT reward_amount_positive_ck CHECK (amount IS NULL OR amount > 0) NOT VALID;
ALTER TABLE hr.reward VALIDATE CONSTRAINT reward_amount_positive_ck;
CREATE INDEX reward_pay_month_ix ON hr.reward (tenant_id, target_pay_month) WHERE status = 'APPROVED';
COMMENT ON COLUMN hr.reward.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.reward.id IS 'pii:P0';
COMMENT ON COLUMN hr.reward.employment_id IS 'pii:P1 employee';
COMMENT ON COLUMN hr.reward.reward_type IS 'pii:P1 CASH | CERTIFICATE | TITLE | IN_KIND';
COMMENT ON COLUMN hr.reward.reward_level IS 'pii:P1 COMPANY | STATE | OTHER';
COMMENT ON COLUMN hr.reward.amount IS 'pii:P2 not encrypted (X-01); shown only with hr.compensation.view';
COMMENT ON COLUMN hr.reward.currency_code IS 'pii:P0';
COMMENT ON COLUMN hr.reward.is_taxable IS 'pii:P1 PIT treatment flag for Payroll';
COMMENT ON COLUMN hr.reward.target_pay_month IS 'pii:P0 pay month Payroll pays it in';
COMMENT ON COLUMN hr.reward.decision_id IS 'pii:P1 decision REWARD';
COMMENT ON COLUMN hr.reward.status IS 'pii:P0 DRAFT | PENDING_APPROVAL | APPROVED | PAID | CANCELLED';
COMMENT ON COLUMN hr.reward.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.reward.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.reward.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.reward.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.reward.version IS 'pii:P0 optimistic lock';
COMMENT ON COLUMN hr.reward.legal_entity_id IS 'pii:P0';
COMMENT ON COLUMN hr.reward.title IS 'pii:P1 e.g. Lao động xuất sắc 2026';
COMMENT ON COLUMN hr.reward.reason IS 'pii:P1';
COMMENT ON COLUMN hr.reward.reward_date IS 'pii:P1';
COMMENT ON COLUMN hr.reward.component_code IS 'pii:P0 payroll pay component (pay.CompensationCatalogueChanged code)';
COMMENT ON COLUMN hr.reward.workflow_instance_id IS 'pii:P0';
COMMENT ON COLUMN hr.reward.approved_at IS 'pii:P0';
COMMENT ON COLUMN hr.reward.cancel_reason IS 'pii:P1';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['hr.liability_case','hr.liability_instalment']
  LOOP
    CALL sys.enable_tenant_rls(t::regclass);
    CALL audit.attach_row_audit(t::regclass);
    CALL sys.attach_touch_trigger(t::regclass);
  END LOOP;
END $$;

GRANT SELECT, INSERT, UPDATE ON hr.liability_case, hr.liability_instalment, hr.reward TO yhrm_app_hr;
