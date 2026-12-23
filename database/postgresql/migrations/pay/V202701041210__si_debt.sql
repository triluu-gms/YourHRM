-- pay: SI liabilities and arrears (BR-PAY-049, Payroll phase 2, Dev3).
--
--   * pay.si_debt_payment    payments of a legal entity to VSS, each applied to one contribution month (the
--                            liability report compares them with the month's SI history: payable, paid, outstanding,
--                            late-payment interest estimated with SI.LATE_PAYMENT.* [verify-legal]). A wrong entry is
--                            cancelled with a reason, never deleted.
--   * pay.si_debt_employee   the employee share of SI a month's net pay could not cover (owed by the employee), to be
--                            recovered in later runs or waived. OPEN -> RECOVERED (fully) | WAIVED.
--   * pay.si_debt_recovery   the recoveries of an employee arrear (append-only): by a run or by hand (cash).
-- Expand only: three new tables.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE pay.si_debt_payment (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  legal_entity_id    uuid NOT NULL,                        -- soft core.legal_entity
  contribution_month sys.month_date NOT NULL,              -- month the payment settles
  paid_on            date NOT NULL,
  amount             sys.money_amount NOT NULL,
  reference          text,                                 -- bank transfer / VSS receipt reference
  note               text,
  status             text NOT NULL DEFAULT 'ACTIVE',       -- ACTIVE | CANCELLED
  cancel_reason      text,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  updated_by         uuid,
  version            int NOT NULL DEFAULT 0,
  CONSTRAINT si_debt_payment_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT si_debt_payment_amount_ck CHECK (amount > 0),
  CONSTRAINT si_debt_payment_status_ck CHECK (status IN ('ACTIVE','CANCELLED')),
  CONSTRAINT si_debt_payment_cancel_ck CHECK (status <> 'CANCELLED' OR cancel_reason IS NOT NULL)
);
CREATE INDEX si_debt_payment_le_ix ON pay.si_debt_payment (tenant_id, legal_entity_id, contribution_month);
COMMENT ON TABLE pay.si_debt_payment IS 'SI payments of a legal entity to VSS per contribution month (BR-PAY-049)';
COMMENT ON COLUMN pay.si_debt_payment.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.si_debt_payment.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.si_debt_payment.legal_entity_id IS 'pii:P0 legal entity (soft reference)';
COMMENT ON COLUMN pay.si_debt_payment.contribution_month IS 'pii:P0 contribution month settled';
COMMENT ON COLUMN pay.si_debt_payment.paid_on IS 'pii:P0 payment date';
COMMENT ON COLUMN pay.si_debt_payment.amount IS 'pii:P0 amount paid (company total, no individual pay)';
COMMENT ON COLUMN pay.si_debt_payment.reference IS 'pii:P0 payment reference';
COMMENT ON COLUMN pay.si_debt_payment.note IS 'pii:P1 free text';
COMMENT ON COLUMN pay.si_debt_payment.status IS 'pii:P0 ACTIVE | CANCELLED';
COMMENT ON COLUMN pay.si_debt_payment.cancel_reason IS 'pii:P1 free text';
COMMENT ON COLUMN pay.si_debt_payment.created_at IS 'pii:P0';
COMMENT ON COLUMN pay.si_debt_payment.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.si_debt_payment.updated_at IS 'pii:P0';
COMMENT ON COLUMN pay.si_debt_payment.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.si_debt_payment.version IS 'pii:P0 optimistic lock';

CREATE TABLE pay.si_debt_employee (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  legal_entity_id    uuid NOT NULL,                        -- soft core.legal_entity
  employment_id      uuid NOT NULL,                        -- soft hr.employment
  person_id          uuid NOT NULL,                        -- soft hr.person
  origin_month       sys.month_date NOT NULL,              -- contribution month not deducted
  owed_amount        sys.money_amount NOT NULL,            -- employee share not covered by the net pay
  recovered_amount   sys.money_amount NOT NULL DEFAULT 0,
  status             text NOT NULL DEFAULT 'OPEN',         -- OPEN | RECOVERED | WAIVED
  source             text NOT NULL DEFAULT 'MANUAL',       -- MANUAL | RUN
  source_run_id      uuid,                                 -- pay.payroll_run that could not deduct it (same schema, soft)
  note               text,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  updated_by         uuid,
  version            int NOT NULL DEFAULT 0,
  CONSTRAINT si_debt_employee_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT si_debt_employee_amount_ck CHECK (owed_amount > 0 AND recovered_amount >= 0
                                               AND recovered_amount <= owed_amount),
  CONSTRAINT si_debt_employee_status_ck CHECK (status IN ('OPEN','RECOVERED','WAIVED')),
  CONSTRAINT si_debt_employee_source_ck CHECK (source IN ('MANUAL','RUN')),
  CONSTRAINT si_debt_employee_recovered_ck CHECK (status <> 'RECOVERED' OR recovered_amount = owed_amount),
  CONSTRAINT si_debt_employee_waive_ck CHECK (status <> 'WAIVED' OR note IS NOT NULL)
);
CREATE INDEX si_debt_employee_le_ix ON pay.si_debt_employee (tenant_id, legal_entity_id, origin_month);
CREATE INDEX si_debt_employee_emp_ix ON pay.si_debt_employee (tenant_id, employment_id, status);
COMMENT ON TABLE pay.si_debt_employee IS
  'Employee SI arrears: the employee share a month''s net pay could not cover, recovered later (BR-PAY-049)';
COMMENT ON COLUMN pay.si_debt_employee.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.si_debt_employee.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.si_debt_employee.legal_entity_id IS 'pii:P0 legal entity (soft reference)';
COMMENT ON COLUMN pay.si_debt_employee.employment_id IS 'pii:P1 employment (soft reference)';
COMMENT ON COLUMN pay.si_debt_employee.person_id IS 'pii:P1 person (soft reference)';
COMMENT ON COLUMN pay.si_debt_employee.origin_month IS 'pii:P0 contribution month';
COMMENT ON COLUMN pay.si_debt_employee.owed_amount IS 'pii:P2 employee share owed';
COMMENT ON COLUMN pay.si_debt_employee.recovered_amount IS 'pii:P2 recovered so far';
COMMENT ON COLUMN pay.si_debt_employee.status IS 'pii:P0 OPEN | RECOVERED | WAIVED';
COMMENT ON COLUMN pay.si_debt_employee.source IS 'pii:P0 MANUAL | RUN';
COMMENT ON COLUMN pay.si_debt_employee.source_run_id IS 'pii:P0 run that could not deduct it';
COMMENT ON COLUMN pay.si_debt_employee.note IS 'pii:P1 free text (reason of a waiver)';
COMMENT ON COLUMN pay.si_debt_employee.created_at IS 'pii:P0';
COMMENT ON COLUMN pay.si_debt_employee.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.si_debt_employee.updated_at IS 'pii:P0';
COMMENT ON COLUMN pay.si_debt_employee.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.si_debt_employee.version IS 'pii:P0 optimistic lock';

CREATE TABLE pay.si_debt_recovery (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  debt_id            uuid NOT NULL,
  amount             sys.money_amount NOT NULL,
  recovered_on       date NOT NULL,
  run_id             uuid,                                 -- pay.payroll_run that deducted it (same schema, soft)
  note               text,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  CONSTRAINT si_debt_recovery_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT si_debt_recovery_debt_fk FOREIGN KEY (tenant_id, debt_id) REFERENCES pay.si_debt_employee (tenant_id, id),
  CONSTRAINT si_debt_recovery_amount_ck CHECK (amount > 0)
);
CREATE INDEX si_debt_recovery_debt_ix ON pay.si_debt_recovery (tenant_id, debt_id);
COMMENT ON TABLE pay.si_debt_recovery IS 'Recoveries of employee SI arrears (BR-PAY-049); append-only';
COMMENT ON COLUMN pay.si_debt_recovery.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.si_debt_recovery.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.si_debt_recovery.debt_id IS 'pii:P0 employee arrear';
COMMENT ON COLUMN pay.si_debt_recovery.amount IS 'pii:P2 amount recovered';
COMMENT ON COLUMN pay.si_debt_recovery.recovered_on IS 'pii:P0 date';
COMMENT ON COLUMN pay.si_debt_recovery.run_id IS 'pii:P0 run that deducted it';
COMMENT ON COLUMN pay.si_debt_recovery.note IS 'pii:P1 free text';
COMMENT ON COLUMN pay.si_debt_recovery.created_at IS 'pii:P0';
COMMENT ON COLUMN pay.si_debt_recovery.created_by IS 'pii:P1 user account';

CREATE OR REPLACE FUNCTION pay.tg_si_debt_recovery_guard()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' AND sys.purge_bypass(OLD.tenant_id) THEN
    RETURN OLD;                                          -- D9 tenant purge (DESIGN §3.7)
  END IF;
  RAISE EXCEPTION 'pay.si_debt_recovery is append-only (BR-PAY-049)' USING ERRCODE = '55000';
END $$;
CREATE TRIGGER trg_si_debt_recovery_guard BEFORE UPDATE OR DELETE ON pay.si_debt_recovery
  FOR EACH ROW EXECUTE FUNCTION pay.tg_si_debt_recovery_guard();

CALL sys.enable_tenant_rls('pay.si_debt_payment'::regclass);
CALL sys.enable_tenant_rls('pay.si_debt_employee'::regclass);
CALL sys.enable_tenant_rls('pay.si_debt_recovery'::regclass);
CALL sys.attach_touch_trigger('pay.si_debt_payment'::regclass);
CALL sys.attach_touch_trigger('pay.si_debt_employee'::regclass);
CALL audit.attach_row_audit('pay.si_debt_payment'::regclass);
CALL audit.attach_row_audit('pay.si_debt_employee'::regclass);
CALL audit.attach_row_audit('pay.si_debt_recovery'::regclass);
GRANT SELECT, INSERT, UPDATE ON pay.si_debt_payment, pay.si_debt_employee TO yhrm_app_pay;
GRANT SELECT, INSERT ON pay.si_debt_recovery TO yhrm_app_pay;
