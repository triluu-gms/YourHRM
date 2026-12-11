-- hr: mandatory labour-contract terms and the authorised signer (BR-PPL-057, US-PPL-055; review 2026-12-07 §3.2, Q2/Q3).
--   * terms        jsonb, the terms written in the contract (Labour Code 2019 art. 21 [verify-legal]): workplace,
--                  working time, pay (basis, amount, currency, payment method and timing), allowances, social
--                  insurance clause, and the employee's address. Editable while DRAFT; at signing the service
--                  completes it from master data (address, workplace from the primary assignment's location, pay
--                  from the salary record when no pay term was entered) and stamps terms_snapshot_at. A signed
--                  contract's terms never change again (later changes go through an appendix).
--                  The national id (CCCD) is NEVER stored here (P3 minimisation, Q2): the contract document reads it
--                  from hr.person at generation time, only for holders of hr.person.view_sensitive, and audits it.
--   * terms_snapshot_at   when the terms were frozen (signing / imported signed contract); NULL = draft / legacy row
--   * signatory_authorisation_no / _date   the authorisation letter (giấy ủy quyền) of a signer who is not the
--                  legal representative; entered by hand, no signer matrix in P1 (Q3)
-- Expand only: every column is nullable, nothing reads them as mandatory.
SET lock_timeout = '3s';

ALTER TABLE hr.contract
  ADD COLUMN IF NOT EXISTS terms                        jsonb,
  ADD COLUMN IF NOT EXISTS terms_snapshot_at            timestamptz,
  ADD COLUMN IF NOT EXISTS signatory_authorisation_no   text,
  ADD COLUMN IF NOT EXISTS signatory_authorisation_date date;

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint
                  WHERE conrelid = 'hr.contract'::regclass AND conname = 'contract_terms_shape_ck') THEN
    -- shape only; the service validates the content. CASE keeps the numeric cast from running on a non-number.
    ALTER TABLE hr.contract ADD CONSTRAINT contract_terms_shape_ck CHECK (
      terms IS NULL OR (
        jsonb_typeof(terms) = 'object'
        AND NOT terms ? 'nationalId'                                     -- P3 never stored in the snapshot
        AND (NOT terms ? 'allowances' OR jsonb_typeof(terms->'allowances') IN ('array','null'))
        AND (NOT terms ? 'payBasis' OR terms->>'payBasis' IS NULL OR terms->>'payBasis' IN ('GROSS','NET'))
        AND (CASE WHEN jsonb_typeof(terms->'salaryAmount') = 'number'
                  THEN (terms->>'salaryAmount')::numeric >= 0
                  ELSE coalesce(jsonb_typeof(terms->'salaryAmount'), 'null') = 'null' END)
      )) NOT VALID;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint
                  WHERE conrelid = 'hr.contract'::regclass AND conname = 'contract_terms_snapshot_ck') THEN
    ALTER TABLE hr.contract ADD CONSTRAINT contract_terms_snapshot_ck
      CHECK (terms_snapshot_at IS NULL OR terms IS NOT NULL) NOT VALID;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint
                  WHERE conrelid = 'hr.contract'::regclass AND conname = 'contract_signatory_authorisation_ck') THEN
    ALTER TABLE hr.contract ADD CONSTRAINT contract_signatory_authorisation_ck CHECK (
      (signatory_authorisation_no IS NULL OR length(btrim(signatory_authorisation_no)) BETWEEN 1 AND 100)
      AND (signatory_authorisation_date IS NULL OR signatory_authorisation_no IS NOT NULL)) NOT VALID;
  END IF;
END $$;
ALTER TABLE hr.contract VALIDATE CONSTRAINT contract_terms_shape_ck;
ALTER TABLE hr.contract VALIDATE CONSTRAINT contract_terms_snapshot_ck;
ALTER TABLE hr.contract VALIDATE CONSTRAINT contract_signatory_authorisation_ck;

COMMENT ON COLUMN hr.contract.terms IS 'pii:P2 contract terms (art. 21 [verify-legal]): workplace, working time, pay and allowances (P2, masked without hr.compensation.view), SI clause, employee address; never the national id';
COMMENT ON COLUMN hr.contract.terms_snapshot_at IS 'pii:P1 when the terms were frozen at signing; NULL = draft or legacy row';
COMMENT ON COLUMN hr.contract.signatory_authorisation_no IS 'pii:P1 number of the authorisation letter (giấy ủy quyền) of the employer''s signer';
COMMENT ON COLUMN hr.contract.signatory_authorisation_date IS 'pii:P1 date of the authorisation letter';
