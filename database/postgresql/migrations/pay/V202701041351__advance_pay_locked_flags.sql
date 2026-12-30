-- pay: the system component ADVANCE_PAY keeps its PIT / SI flags off (decision PAY-P2-27, BR-PAY-090, Dev4 pay-p2).
-- The advance paid in an OFFCYCLE (ADVANCE) run is recovered from the regular run of the deduction month, which
-- taxes and insures the full salary; an ADVANCE_PAY version that is TAXABLE or in the SI / trade-union basis would
-- tax or insure the same money twice. The application seeds the component (is_system, one ACTIVE MANUAL version,
-- EXEMPT, no basis) per tenant on first use and refuses other flags (422 component-flags-locked); this trigger is the
-- database backstop for the same rule.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE OR REPLACE FUNCTION pay.tg_component_locked_flags()
RETURNS trigger LANGUAGE plpgsql
AS $$
BEGIN
  IF (NEW.pit_treatment <> 'EXEMPT' OR NEW.is_si_basis OR NEW.is_tu_basis)
     AND EXISTS (SELECT 1 FROM pay.salary_component c
                  WHERE c.tenant_id = NEW.tenant_id AND c.id = NEW.component_id
                    AND c.is_system AND c.code = 'ADVANCE_PAY') THEN
    RAISE EXCEPTION 'pay.component_version %: the PIT / SI flags of the system component ADVANCE_PAY are locked'
      ' (EXEMPT, not in the SI or trade-union basis)', NEW.id USING ERRCODE = '23514';
  END IF;
  RETURN NEW;
END $$;

DROP TRIGGER IF EXISTS trg_component_locked_flags ON pay.component_version;
CREATE TRIGGER trg_component_locked_flags BEFORE INSERT OR UPDATE ON pay.component_version
  FOR EACH ROW EXECUTE FUNCTION pay.tg_component_locked_flags();
