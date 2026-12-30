-- pay: retroactive SI adjustments with late-payment interest (BR-PAY-048, Payroll phase 2, Dev3).
--
--   * pay.si_retro_adjustment  one row per employment x origin month x insurance type whose contribution changed after
--                              the month was declared: a retro recalculation (the SI row of a past month superseded by a
--                              later paying run or by a manual adjustment), a late increase (báo tăng muộn) or a manual
--                              correction. Carries the old / new SI salary and contribution deltas, the late-payment
--                              interest estimated from the legal values SI.LATE_PAYMENT.* [verify-legal], and the D02-LT
--                              month whose declaration lists it (change RETRO / INCREASE for the origin month).
--                              DETECTED -> CONFIRMED -> DECLARED (the D02-LT of declaration_month exported); DISMISSED.
-- Expand only: one new table.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE pay.si_retro_adjustment (
  tenant_id             uuid NOT NULL,
  id                    uuid NOT NULL DEFAULT sys.uuid_v7(),
  legal_entity_id       uuid NOT NULL,                     -- soft core.legal_entity (data scope)
  employment_id         uuid NOT NULL,                     -- soft hr.employment
  person_id             uuid NOT NULL,                     -- soft hr.person
  origin_month          sys.month_date NOT NULL,           -- contribution month adjusted
  insurance_type        text NOT NULL,                     -- SI | HI | UI | OA_OD
  cause                 text NOT NULL,                     -- RETRO_RECALC | LATE_INCREASE | MANUAL
  old_contribution_id   uuid,                              -- pay.si_contribution superseded (same schema, soft)
  new_contribution_id   uuid,                              -- pay.si_contribution in force after the adjustment
  old_basis_amount      sys.money_amount,
  new_basis_amount      sys.money_amount,
  ee_delta_amount       sys.money_amount NOT NULL DEFAULT 0, -- signed: new - old employee contribution
  er_delta_amount       sys.money_amount NOT NULL DEFAULT 0, -- signed: new - old employer contribution
  due_date              date,                              -- statutory due date of the origin month [verify-legal]
  interest_as_of        date,                              -- day the interest was estimated to
  late_days             int,
  interest_rate         sys.rate,                          -- daily rate (fraction) from the legal pack
  interest_amount       sys.money_amount,                  -- NULL: legal value missing
  declaration_month     sys.month_date NOT NULL,           -- D02-LT month that declares it
  declared_declaration_id uuid,                            -- pay.si_declaration exported with it (same schema, soft)
  status                text NOT NULL DEFAULT 'DETECTED',  -- DETECTED | CONFIRMED | DECLARED | DISMISSED
  note                  text,
  created_at            timestamptz NOT NULL DEFAULT now(),
  created_by            uuid,
  updated_at            timestamptz NOT NULL DEFAULT now(),
  updated_by            uuid,
  version               int NOT NULL DEFAULT 0,
  CONSTRAINT si_retro_adjustment_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT si_retro_adjustment_type_ck CHECK (insurance_type IN ('SI','HI','UI','OA_OD')),
  CONSTRAINT si_retro_adjustment_cause_ck CHECK (cause IN ('RETRO_RECALC','LATE_INCREASE','MANUAL')),
  CONSTRAINT si_retro_adjustment_status_ck CHECK (status IN ('DETECTED','CONFIRMED','DECLARED','DISMISSED')),
  CONSTRAINT si_retro_adjustment_month_ck CHECK (declaration_month > origin_month),
  CONSTRAINT si_retro_adjustment_days_ck CHECK (late_days IS NULL OR late_days >= 0),
  CONSTRAINT si_retro_adjustment_dismiss_ck CHECK (status <> 'DISMISSED' OR note IS NOT NULL)
);
-- a detected retro recalculation is recorded once per new SI row and type
CREATE UNIQUE INDEX si_retro_adjustment_new_uq ON pay.si_retro_adjustment (tenant_id, new_contribution_id, insurance_type)
  WHERE cause = 'RETRO_RECALC';
CREATE INDEX si_retro_adjustment_le_ix ON pay.si_retro_adjustment (tenant_id, legal_entity_id, declaration_month, status);
CREATE INDEX si_retro_adjustment_emp_ix ON pay.si_retro_adjustment (tenant_id, employment_id, origin_month);

COMMENT ON TABLE pay.si_retro_adjustment IS
  'Retroactive SI adjustments of past contribution months with late-payment interest (BR-PAY-048), listed on D02-LT';
COMMENT ON COLUMN pay.si_retro_adjustment.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.si_retro_adjustment.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.si_retro_adjustment.legal_entity_id IS 'pii:P0 legal entity (soft reference)';
COMMENT ON COLUMN pay.si_retro_adjustment.employment_id IS 'pii:P1 employment (soft reference)';
COMMENT ON COLUMN pay.si_retro_adjustment.person_id IS 'pii:P1 person (soft reference)';
COMMENT ON COLUMN pay.si_retro_adjustment.origin_month IS 'pii:P0 contribution month adjusted';
COMMENT ON COLUMN pay.si_retro_adjustment.insurance_type IS 'pii:P0 SI | HI | UI | OA_OD';
COMMENT ON COLUMN pay.si_retro_adjustment.cause IS 'pii:P0 RETRO_RECALC | LATE_INCREASE | MANUAL';
COMMENT ON COLUMN pay.si_retro_adjustment.old_contribution_id IS 'pii:P0 superseded pay.si_contribution row';
COMMENT ON COLUMN pay.si_retro_adjustment.new_contribution_id IS 'pii:P0 pay.si_contribution row in force after it';
COMMENT ON COLUMN pay.si_retro_adjustment.old_basis_amount IS 'pii:P2 SI salary before';
COMMENT ON COLUMN pay.si_retro_adjustment.new_basis_amount IS 'pii:P2 SI salary after';
COMMENT ON COLUMN pay.si_retro_adjustment.ee_delta_amount IS 'pii:P2 employee contribution delta (signed)';
COMMENT ON COLUMN pay.si_retro_adjustment.er_delta_amount IS 'pii:P2 employer contribution delta (signed)';
COMMENT ON COLUMN pay.si_retro_adjustment.due_date IS 'pii:P0 statutory due date of the origin month';
COMMENT ON COLUMN pay.si_retro_adjustment.interest_as_of IS 'pii:P0 day the interest is estimated to';
COMMENT ON COLUMN pay.si_retro_adjustment.late_days IS 'pii:P0 days after the due date';
COMMENT ON COLUMN pay.si_retro_adjustment.interest_rate IS 'pii:P0 daily late-payment rate (legal pack)';
COMMENT ON COLUMN pay.si_retro_adjustment.interest_amount IS 'pii:P2 estimated late-payment interest';
COMMENT ON COLUMN pay.si_retro_adjustment.declaration_month IS 'pii:P0 D02-LT month that declares it';
COMMENT ON COLUMN pay.si_retro_adjustment.declared_declaration_id IS 'pii:P0 exported pay.si_declaration';
COMMENT ON COLUMN pay.si_retro_adjustment.status IS 'pii:P0 DETECTED | CONFIRMED | DECLARED | DISMISSED';
COMMENT ON COLUMN pay.si_retro_adjustment.note IS 'pii:P1 free text (reason of a dismissal)';
COMMENT ON COLUMN pay.si_retro_adjustment.created_at IS 'pii:P0';
COMMENT ON COLUMN pay.si_retro_adjustment.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.si_retro_adjustment.updated_at IS 'pii:P0';
COMMENT ON COLUMN pay.si_retro_adjustment.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.si_retro_adjustment.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('pay.si_retro_adjustment'::regclass);
CALL sys.attach_touch_trigger('pay.si_retro_adjustment'::regclass);
CALL audit.attach_row_audit('pay.si_retro_adjustment'::regclass);
GRANT SELECT, INSERT, UPDATE ON pay.si_retro_adjustment TO yhrm_app_pay;
