-- hr: a contract keeps its job title and the agreed probation pay (BR-PPL-051, US-PPL-047/048).
-- Editing a draft contract kept losing terms the user entered (commit c226217, drafted as DDL v0.8).
--   * job_title_id      -> core.job_title (soft, no cross-schema FK); NULL = the primary assignment's job title
--   * probation_pay_pct  probation pay agreed in the contract, % of the job's salary; the service checks it
--                        against legal parameter contract.probation.min_pay_pct
-- Expand only: both columns are nullable, nothing reads them as mandatory.
-- Idempotent on purpose: developer databases got these columns by hand (ALTER from the v0.8 header note)
-- before the Flyway pipeline existed.
SET lock_timeout = '3s';

ALTER TABLE hr.contract
  ADD COLUMN IF NOT EXISTS probation_pay_pct numeric(5,2),
  ADD COLUMN IF NOT EXISTS job_title_id      uuid;

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint
                  WHERE conrelid = 'hr.contract'::regclass AND conname = 'contract_probation_pay_ck') THEN
    ALTER TABLE hr.contract ADD CONSTRAINT contract_probation_pay_ck
      CHECK (probation_pay_pct IS NULL OR probation_pay_pct BETWEEN 0 AND 100) NOT VALID;
  END IF;
END $$;
ALTER TABLE hr.contract VALIDATE CONSTRAINT contract_probation_pay_ck;

COMMENT ON COLUMN hr.contract.probation_pay_pct IS 'pii:P2 agreed probation pay, % of the job''s salary (BR-PPL-051)';
COMMENT ON COLUMN hr.contract.job_title_id IS 'pii:P1 -> core.job_title (soft); NULL = the primary assignment''s job title';
