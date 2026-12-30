-- pay: automatic recovery of employee SI arrears by later runs (BR-PAY-049, decision PAY-P2C-01, P2C round 2 Dev6).
--
--   * pay.si_debt_recovery gets the kind of a row: MANUAL (entered by C&B, as before; every existing row), RUN (the
--     deduction of an approved run) or REVERSAL (the run that recovered it was unlocked / reversed: the amount is
--     opened again). The table stays append-only:
--     a reversal is a new row pointing at the recovery it takes back (reverses_id, same table, soft).
--   * The locked-flags trigger also covers the system DEDUCTION SI_ARREARS_RECOVERY: a version of it is never
--     PIT-deductible (pit_treatment TAXABLE) nor in the SI / trade-union basis; the employee share was already left
--     out of the taxable income of the month it arose.
-- Expand only: two columns with a constant default / nullable, a CHECK added NOT VALID and validated in
-- V202702031501 in a transaction of its own, and a replaced trigger function.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

ALTER TABLE pay.si_debt_recovery ADD COLUMN kind text NOT NULL DEFAULT 'MANUAL';
ALTER TABLE pay.si_debt_recovery ADD COLUMN reverses_id uuid;
ALTER TABLE pay.si_debt_recovery ADD CONSTRAINT si_debt_recovery_kind_ck
  CHECK (kind IN ('MANUAL','RUN','REVERSAL') AND (kind = 'REVERSAL') = (reverses_id IS NOT NULL)) NOT VALID;
COMMENT ON COLUMN pay.si_debt_recovery.kind IS
  'pii:P0 MANUAL | RUN (deducted by an approved run) | REVERSAL (that run was unlocked / reversed, PAY-P2C-01)';
COMMENT ON COLUMN pay.si_debt_recovery.reverses_id IS 'pii:P0 recovery row a REVERSAL takes back (same table, soft)';

CREATE OR REPLACE FUNCTION pay.tg_component_locked_flags()
RETURNS trigger LANGUAGE plpgsql
AS $$
DECLARE
  v_code text;
BEGIN
  SELECT c.code INTO v_code FROM pay.salary_component c
   WHERE c.tenant_id = NEW.tenant_id AND c.id = NEW.component_id AND c.is_system
     AND c.code IN ('ADVANCE_PAY','SI_ARREARS_RECOVERY');
  IF v_code = 'ADVANCE_PAY' AND (NEW.pit_treatment <> 'EXEMPT' OR NEW.is_si_basis OR NEW.is_tu_basis) THEN
    RAISE EXCEPTION 'pay.component_version %: the PIT / SI flags of the system component ADVANCE_PAY are locked'
      ' (EXEMPT, not in the SI or trade-union basis)', NEW.id USING ERRCODE = '23514';
  END IF;
  IF v_code = 'SI_ARREARS_RECOVERY' AND (NEW.pit_treatment <> 'TAXABLE' OR NEW.is_si_basis OR NEW.is_tu_basis) THEN
    RAISE EXCEPTION 'pay.component_version %: the PIT / SI flags of the system component SI_ARREARS_RECOVERY are'
      ' locked (TAXABLE = not PIT-deductible, not in the SI or trade-union basis)', NEW.id USING ERRCODE = '23514';
  END IF;
  RETURN NEW;
END $$;
